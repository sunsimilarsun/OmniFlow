package dev.omniflow.omniflow

/** Conservative guardrails for permanent downloads, not an exact per-byte quota.
 * A large in-flight segment can exceed the threshold before the next check.
 */
object MediaStoragePolicy {
    const val MIN_FREE_BYTES = 512L * 1024 * 1024
    const val GIB = 1024L * 1024 * 1024
    const val DEFAULT_MAX_BYTES = 4L * GIB
    const val USER_PAUSE = 1
    const val LOW_SPACE = 2
    const val LIBRARY_LIMIT = 3
    const val STORAGE_CHECK_FAILED = 4

    val allowedGiB = listOf(1, 2, 4, 8, 16)

    fun validLimit(bytes: Long): Boolean = allowedGiB.any { it * GIB == bytes }

    fun stopReason(freeBytes: Long, libraryBytes: Long, maxBytes: Long): Int {
        if (freeBytes < MIN_FREE_BYTES) return LOW_SPACE
        if (libraryBytes >= maxBytes) return LIBRARY_LIMIT
        return DownloadReason.NONE
    }

    fun label(reason: Int): String = when (reason) {
        USER_PAUSE -> "已由用户暂停"
        LOW_SPACE -> "存储空间不足，已保护性暂停"
        LIBRARY_LIMIT -> "已达到媒体库容量上限"
        STORAGE_CHECK_FAILED -> "无法核验存储空间，已保护性暂停"
        else -> "暂停"
    }

    private object DownloadReason { const val NONE = 0 }
}
