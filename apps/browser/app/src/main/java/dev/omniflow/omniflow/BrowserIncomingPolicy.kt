package dev.omniflow.omniflow

/**
 * External input has no blank-page fallback and never submits a web search by
 * itself. Editable text is returned separately so the caller can show feedback
 * without losing the user's input or interpreting an invalid link as home.
 */
internal object BrowserIncomingPolicy {
    data class Result(val url: String? = null, val searchText: String? = null, val error: String? = null)
    private val explicitScheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

    fun parse(raw: String?): Result {
        if (raw.isNullOrBlank()) return Result(error = "未收到网址或搜索文字")
        if (raw.length > BrowserUrlPolicy.MAX_URL_LENGTH) {
            return Result(error = "收到的内容超过 16,384 字符，请缩短后重新分享；未截断或打开内容")
        }
        val text = raw.trim()
        fun invalid(message: String) = Result(searchText = text, error = message)
        if (text.any { it.isISOControl() }) return invalid("内容含有不支持的控制字符，请编辑后重试")

        val http = text.startsWith("https://", true) || text.startsWith("http://", true)
        val domain = text.none(Char::isWhitespace) && !text.contains('@') &&
            (text.substringBefore('/').contains('.') || text.startsWith("localhost:", true))
        if (http || domain) {
            val resolved = BrowserSearchPolicy.resolve(text)
            return if (resolved != null && resolved.length <= BrowserUrlPolicy.MAX_URL_LENGTH &&
                (resolved.startsWith("https://", true) || resolved.startsWith("http://", true))) {
                Result(url = resolved)
            } else invalid("网址格式无效，或含身份信息、无效端口；请检查并编辑后重试")
        }
        if (explicitScheme.containsMatchIn(text) || (text.none(Char::isWhitespace) && text.contains("://"))) {
            return invalid("仅支持 HTTP(S) 网页地址；请编辑内容后重试")
        }
        return Result(searchText = text)
    }
}
