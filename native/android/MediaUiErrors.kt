package dev.omniflow.omniflow

/** Fixed error codes only; exception messages can contain URL credentials. */
internal object MediaUiErrors {
    fun describe(error: Throwable): String = when ((error as? MediaTransferException)?.detail) {
        "CONTENT_ETAG_CHANGED" -> "服务器返回了不同的内容版本标识，不能和原缓存拼接。可不使用旧缓存重新在线播放，或确认后重新保存。"
        "CONTENT_LENGTH_CHANGED" -> "服务器报告的文件总长度发生变化，已停止拼接旧缓存。请核对来源后重新打开或保存。"
        "CONTENT_DATE_CHANGED" -> "服务器报告的资源修改时间发生变化，不能确认仍是原来的内容。"
        "VALIDATOR_ABSENT" -> "服务器没有提供可用于续读的内容校验标识，无法证明新响应与已播部分一致；这不表示资源一定变了。"
        "VALIDATOR_WEAK_DATE" -> "服务器仅提供弱校验标识或无法确认强度的修改时间，无法安全接着旧缓存读取。"
        "VALIDATOR_MISSING" -> "续读响应缺少原先使用的校验标识，已保留旧数据并停止拼接；并非已确认内容变化。"
        "VALIDATOR_ADDED" -> "原缓存没有可靠校验标识，新响应的标识不能补证明已缓存的旧字节。"
        "REDIRECT_CHANGED" -> "资源跳转到了不同下载地址，可能是CDN或临时链接更新；尚不能确认与旧缓存是同一份内容。"
        "SELECTION_CANCELLED" -> "已取消保存，未提交新的下载任务。"
        "TRACK_SELECTION_EMPTY" -> "请至少选择一条视频或音频轨道；每个媒体段都需要完整选择。"
        "WAITING_WIFI" -> "等待非计费 Wi-Fi；也可在设置中明确允许流量下载"
        "RANGE_UNSUPPORTED" -> "源站不支持范围读取，不能保证此资源边下边播；请改为仅下载，完成后播放"
        "LIVE_UNSUPPORTED", "NOT_VOD" -> "此资源没有点播结束边界，只能播放；本轮未实现直播录制"
        "REFRESH_REQUIRED", "AUTH_REFRESH_REQUIRED", "AUTH_REQUIRED", "LINK_EXPIRED", "NEEDS_REFRESH" -> "链接或授权已过期，请更新来源后重试"
        "LOW_SPACE", "STORAGE_FULL", "INSUFFICIENT_STORAGE", "QUOTA_EXCEEDED" -> "可用空间或媒体库额度不足，请清理或调整容量上限"
        "CONTENT_CHANGED" -> "资源内容版本已经变化；暂停恢复以避免拼接不同版本"
        "UNVERIFIABLE_RESUME" -> "无法核验原资源版本，已暂停恢复；请核对来源后重新保存"
        "RANGE_NOT_SATISFIABLE", "INVALID_CONTENT_RANGE" -> "服务端返回的字节范围不匹配；请更新链接或改为完整下载"
        "NETWORK_ERROR", "NETWORK_TIMEOUT", "HTTP_ERROR", "PREPARE_TIMEOUT" -> "网络请求未完成；请检查连接后重试，原保存记录已保留"
        "OFFLINE_INCOMPLETE" -> "已保存记录中的媒体数据不完整；严格离线未回退网络，请在下载列表处理"
        "TRACKS_UNAVAILABLE" -> "无法确认可保存的完整音视频轨道，本次未建立持久下载"
        "DRM_UNSUPPORTED" -> "此资源需要 DRM 许可，当前未实现其离线下载；请使用具有相应授权的播放器"
        "BACKGROUND_START_RESTRICTED" -> "系统限制了后台任务启动，请保持 Media 页面可见并再次操作"
        "STORAGE_ERROR", "PERSISTENCE_FAILED" -> "任务记录或缓存存储不可用，请检查存储后重试"
        "PERSISTENCE_PENDING" -> "保存回执尚未确认，请先查看下载列表，避免重复提交"
        "UNSUPPORTED_EXPORT" -> "此媒体支持 App 内离线播放，尚不支持合并为普通 MP4 导出"
        "RESOURCE_IN_USE" -> "媒体仍被播放会话引用，请先在播放器停止播放会话，再删除"
        "RESOURCE_REMOVING", "BUSY", "RESOURCE_BUSY" -> "资源正在读写或删除，请稍后重试"
        else -> "操作未完成，请检查网络、访问授权、格式和存储；没有自动重复创建任务"
    }

    const val VALIDATION_HELP = "UA用于向网站说明客户端类型，不是内容版本校验器。只有来源明确要求时才设置UA；盲目更换UA可能得到另一份内容。旧下载和缓存不会自动清空。"
}
