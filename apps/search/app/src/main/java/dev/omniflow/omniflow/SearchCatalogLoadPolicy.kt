package dev.omniflow.omniflow

/** Only an explicit catalog action may enumerate device-wide candidates. */
internal object SearchCatalogLoadPolicy {
    fun <T> discovery(explicitRequest: Boolean, scan: () -> T): T? =
        if (explicitRequest) scan() else null

    fun summary(loading: Boolean, scanning: Boolean, discovered: Boolean): String = when {
        loading && scanning -> "正在实验发现…（保留已有入口）"
        loading -> "正在读取常用与已保存入口…"
        discovered -> "含本次实验发现 · 候选仍须验证"
        else -> "常用与已保存 · 尚未扫描本机"
    }
}
