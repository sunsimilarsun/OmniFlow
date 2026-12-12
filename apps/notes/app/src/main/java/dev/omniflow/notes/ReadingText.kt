package dev.omniflow.notes

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan

/**
 * Deliberately small, local formatting vocabulary. No HTML, WebView, URL spans,
 * images, plugins or external loads. Unmatched delimiters remain ordinary text.
 */
internal object ReadingText {
    private const val MAX_SPANS = 800

    fun excerpt(value: String): String {
        val clean = value.removePrefix("## ").removePrefix("# ").removePrefix("> ")
            .replace("- [ ] ","☐ ").replace("- [x] ","☑ ",ignoreCase=true)
            .replace(Regex("""\*\*([^*]+)\*\*"""),"$1")
            .replace(Regex("""\s{2,}""")," ").trim()
        return clean.ifEmpty { value }
    }

    fun render(input: String): CharSequence {
        val result = SpannableStringBuilder()
        var spans = 0
        fun add(span: Any, start: Int) {
            if (start < result.length && spans < MAX_SPANS) {
                result.setSpan(span,start,result.length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                spans++
            }
        }
        fun inline(value: String) {
            var start = 0
            while (spans < MAX_SPANS) {
                val left = value.indexOf("**",start)
                if (left < 0) break
                val right = value.indexOf("**",left+2)
                if (right < 0) break
                if (right == left + 2) {
                    result.append(value,start,right+2)
                } else {
                    result.append(value,start,left)
                    val boldStart = result.length
                    result.append(value,left+2,right)
                    add(StyleSpan(Typeface.BOLD),boldStart)
                }
                start = right + 2
            }
            result.append(value,start,value.length)
        }
        var first = true
        for (line in input.lineSequence()) {
            if (!first) result.append('\n')
            first = false
            val from = result.length
            when {
                spans >= MAX_SPANS -> result.append(line)
                line.startsWith("# ") || line.startsWith("## ") -> {
                    inline(line.substringAfter(' '))
                    add(RelativeSizeSpan(if (line.startsWith("## ")) 1.12f else 1.25f),from)
                    add(StyleSpan(Typeface.BOLD),from)
                }
                line.startsWith("> ") -> {
                    result.append("▎ ")
                    inline(line.drop(2))
                    add(ForegroundColorSpan(GREEN),from)
                }
                line.startsWith("- [ ] ") -> { result.append("☐  "); inline(line.drop(6)) }
                line.startsWith("- [x] ",true) -> { result.append("☑  "); inline(line.drop(6)) }
                line.startsWith("- ") -> { result.append("•   "); inline(line.drop(2)) }
                else -> inline(line)
            }
        }
        return result
    }
}
