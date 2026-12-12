package dev.omniflow.ai

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.io.IOException

/** The document picker receives a file name only. User text is written after explicit selection. */
internal enum class Format(val mime: String, val suffix: String, val label: String) {
    TEMPLATE("text/plain", "txt", "模板原文"),
    DRAFT("application/json", "json", "草稿和变量"),
    PREVIEW("text/plain", "txt", "展开文本"),
    HISTORY("text/plain", "txt", "历史文本"),
}

internal data class ExportSpec(val id: String, val revision: Long, val format: Format, val digest: String) {
    private fun verify(doc: Document): String {
        if (doc.id != id || doc.revision != revision) throw Problem("内容已变化，请重新预览后导出。")
        val text = content(doc, format)
        if (Document.sha256(text) != digest) throw Problem("导出内容发生变化，请重新确认。")
        return text
    }

    fun picker(): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = format.mime
        putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        putExtra(Intent.EXTRA_TITLE, "OmniFlow-AI-" + format.label + "." + format.suffix)
    }

    @Throws(IOException::class)
    fun write(resolver: ContentResolver, uri: Uri, doc: Document) {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrBlank()) {
            throw Problem("保存位置无效，未写入文件。")
        }
        val bytes = verify(doc).toByteArray(Charsets.UTF_8)
        val out = resolver.openOutputStream(uri, "wt") ?: throw IOException()
        out.use {
            it.write(bytes)
            it.flush()
        }
    }

    companion object {
        fun prepare(doc: Document, format: Format): ExportSpec {
            val text = content(doc, format)
            return ExportSpec(doc.id, doc.revision, format, Document.sha256(text))
        }

        fun content(doc: Document, format: Format): String {
            doc.validateForSave()
            return when (format) {
                Format.TEMPLATE -> {
                    require(doc.kind == Kind.TEMPLATE)
                    doc.pattern
                }
                Format.DRAFT -> {
                    require(doc.kind == Kind.DRAFT)
                    JSONObject().apply {
                        put("format", "omniflow.offline-prompt-draft.v1")
                        put("title", doc.title)
                        put("template", doc.pattern)
                        put("variables", JSONObject(doc.inputs.toSortedMap()))
                        put("sourceTitle", doc.originTitle)
                        put("sourceRevision", doc.originRevision)
                        put("revision", doc.revision)
                    }.toString(2)
                }
                Format.PREVIEW -> {
                    require(doc.kind == Kind.DRAFT)
                    doc.render()
                }
                Format.HISTORY -> {
                    require(doc.kind == Kind.HISTORY)
                    doc.expanded
                }
            }
        }
    }
}
