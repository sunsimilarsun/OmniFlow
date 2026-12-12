package dev.omniflow.omniflow

import android.content.ContentProvider
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import dev.omniflow.media.R
import java.io.FileNotFoundException

/** Debug only. The normal local player reads exactly two private, immutable APK resources. */
class MediaSampleProvider : ContentProvider() {
    override fun onCreate() = true

    private fun sample(uri: Uri): Int? {
        val base = "content://${checkNotNull(context).packageName}.samples/"
        return when (uri.toString()) {
            base + "valley.wav" -> R.raw.valley
            base + "coast.wav" -> R.raw.coast
            else -> null
        }
    }

    override fun getType(uri: Uri) = sample(uri)?.let { "audio/wav" }

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read only")
        val raw = sample(uri) ?: throw FileNotFoundException("Unknown sample")
        return checkNotNull(context).resources.openRawResourceFd(raw)
            ?: throw FileNotFoundException("Sample must be uncompressed")
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?,
                        selectionArgs: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
}
