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
    const val AUTH_REFRESH_REQUIRED = 5
    const val CONTENT_CHANGED = 6
    const val RANGE_UNSUPPORTED = 7
    const val SYSTEM_TIMEOUT = 8
    const val WAITING_WIFI = 9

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
        AUTH_REFRESH_REQUIRED -> "链接或访问授权已失效，请更新链接"
        CONTENT_CHANGED -> "资源版本已变化或无法核验，未拼接旧数据；请重新保存"
        RANGE_UNSUPPORTED -> "服务器范围请求异常，请完整下载或更新链接"
        SYSTEM_TIMEOUT -> "系统后台下载时限已到，请在前台继续"
        WAITING_WIFI -> "等待非计费 Wi-Fi；用户暂停不会自动恢复"
        else -> "暂停"
    }

    private object DownloadReason { const val NONE = 0 }
}
