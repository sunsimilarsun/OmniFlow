package dev.omniflow.omniflow

import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.CancellationException

/** Query-local planning and failure isolation. No persisted queries or access decisions. */
internal object SearchQueryBatchPolicy {
    private val whitespace = Regex("\\s+")
    private val folded = SearchPreparedTextCache<String, String>(1024)
    fun fold(value: String): String = folded.get(value, value.length) {
        Normalizer.normalize(value, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT).trim().replace(whitespace, " ")
    }

    /** Keep phrase boundaries and all distinct terms, without repeating NFKC/case-equivalent lookups. */
    fun variants(parsed: SearchQueryParser.Parsed): List<String> {
        if (parsed.error != null || parsed.kind !in setOf(SearchQueryParser.Kind.TEXT, SearchQueryParser.Kind.COMMAND))
            return emptyList()
        return parsed.terms.map(::fold).filter(String::isNotEmpty).distinct()
    }

    data class Batch<T>(val values: List<T>, val failures: Int)
    fun <T> collect(queries: List<String>, checkCancelled: () -> Unit,
                   isCancellation: (Exception) -> Boolean = { false }, read: (String) -> T): Batch<T> {
        val values = ArrayList<T>(queries.size)
        var failures = 0
        for (query in queries) {
            checkCancelled()
            try {
                val result = read(query)
                checkCancelled()
                values += result
            } catch (error: Exception) {
                if (error is InterruptedException) { Thread.currentThread().interrupt(); throw error }
                if (error is CancellationException || isCancellation(error)) throw error
                checkCancelled() // Cancellation is never downgraded into a partial-success result.
                failures++
            }
        }
        checkCancelled()
        return Batch(values, failures)
    }

    /** Preserve the most actionable problem, including one occurring after the first keyword. */
    fun mergeStatus(values: List<String>): String {
        val states = values.distinct()
        if (states.isEmpty()) return "not_searched"
        val problems = listOf("permission_denied", "permission_required", "host_permission_required",
            "user_locked", "query_failed", "service_unavailable", "timeout", "unsupported")
        problems.firstOrNull { it in states }?.let { return it }
        states.firstOrNull { it !in setOf("available", "empty", "disabled", "not_searched", "short_query") }
            ?.let { return it } // Do not turn an unknown failure code into an empty result.
        return listOf("available", "empty", "short_query", "disabled", "not_searched").first { it in states }
    }

    fun problem(label: String, code: String?): String? = when (code) {
        null, "available", "empty", "disabled", "not_searched", "short_query" -> null
        "permission_denied", "permission_required", "host_permission_required" -> "$label：缺少访问权限或资格，请到权限与能力中核查"
        "user_locked" -> "$label：当前用户资料未解锁"
        "timeout" -> "$label：查询超时，不能视为没有匹配"
        "unsupported" -> "$label：当前系统不支持"
        "truncated" -> "$label：已达到读取上限，结果可能不完整；请缩小查询范围"
        else -> "$label：查询未完整返回，其他有效结果仍保留；请刷新或检查权限"
    }
}
