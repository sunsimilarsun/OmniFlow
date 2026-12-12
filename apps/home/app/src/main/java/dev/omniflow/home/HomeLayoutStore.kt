package dev.omniflow.home

import android.content.Context
import android.os.Looper
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/**
 * Adapted from native/android/HomeLayoutStore.kt at a6ebc5a.
 * Same single-writer, revision check, bounded I/O and atomic replacement.
 * No legacy app migration, user/profile inspection, or system widget journal.
 */
internal class HomeLayoutStore(context: Context) {
    private val folder = File(context.applicationContext.noBackupFilesDir, "home_layout")
    private val current = File(folder, "layout.json")
    private val reserve = File(folder, "safety.json")

    companion object {
        val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "HomeIo") }
        private val lock = Any()
    }

    private fun offMain() {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Layout I/O cannot block the UI" }
    }

    private fun exists(file: File) = file.exists() || File(file.path + ".bak").exists()

    private fun read(file: File): Snapshot {
        val bytes = AtomicFile(file).openRead().use { stream ->
            val out = ByteArrayOutputStream()
            val chunk = ByteArray(4096)
            while (true) {
                val size = stream.read(chunk)
                if (size == -1) break
                require(out.size() + size <= HomeJson.MAX_BYTES)
                out.write(chunk, 0, size)
            }
            out.toByteArray()
        }
        return HomeJson.decode(bytes.decodeToString(throwOnInvalidSequence = true))
    }

    private fun write(file: File, data: Snapshot) {
        val bytes = HomeJson.encode(data).toByteArray()
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Cannot create Home directory")
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            atomic.finishWrite(stream)
        } catch (error: Exception) {
            atomic.failWrite(stream)
            throw error
        }
        if (read(file) != data) throw IOException("Home write verification failed")
    }

    fun load(): Snapshot = synchronized(lock) {
        offMain()
        when {
            exists(current) -> read(current)
            exists(reserve) -> throw IOException("Primary layout missing")
            else -> Snapshot()
        }
    }

    fun save(revision: Long, board: Board): Snapshot = synchronized(lock) {
        offMain()
        val old = load()
        if (revision != old.revision) throw LayoutChanged()
        val next = old.commit(board)
        if (old != next) {
            write(reserve, old)
            write(current, next)
        }
        next
    }

    /** Explicit recovery only. Unknown future formats may never be downgraded. */
    fun recover(): Snapshot = synchronized(lock) {
        offMain()
        if (exists(current)) {
            try {
                return@synchronized read(current)
            } catch (e: FutureSchema) {
                throw e
            } catch (_: Exception) {
                // The invalid original is archived before committing the safety copy.
            }
        }
        val good = read(reserve)
        if (current.exists()) {
            // Preserve earlier corrupt records if recovery is needed more than once.
            var archive = File(folder, "unreadable.json")
            var index = 1
            while (archive.exists()) archive = File(folder, "unreadable-${index++}.json")
            if (!current.renameTo(archive)) throw IOException("Archive failed")
        }
        write(current, good)
        good
    }
}
