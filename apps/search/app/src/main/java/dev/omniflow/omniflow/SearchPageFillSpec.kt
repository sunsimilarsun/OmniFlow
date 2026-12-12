package dev.omniflow.omniflow

import org.json.JSONObject

/** An explicitly configured search field in the rule's target app. */
data class SearchPageFillSpec(
    val editorId: String = "",
    val editorHint: String = "",
    val marker: String = "",
    val homeClass: String = "",
    val buttonId: String = "",
    val buttonLabel: String = ""
) {
    fun validate(packageName: String) {
        require(SourceIconSpec.validPackage(packageName)) { "自动填词需要有效的目标包名" }
        fun validId(id: String) = id.isEmpty() ||
            id.length <= 512 && resourceName.matches(id.removePrefix("$packageName:id/"))
        fun validLabel(label: String) = label.isEmpty() ||
            label == label.trim() && StaticShortcutPolicy.validText(label, 200)
        require(validId(editorId) && validId(buttonId)) { "控件 ID 需要使用短名称或目标包的完整资源 ID" }
        require(validLabel(editorHint) && validLabel(buttonLabel)) { "提示和按钮名称须为 200 字以内的单行文字" }
        require(if (":id/" in marker) validId(marker) else validLabel(marker)) {
            "页面标记须为目标应用的资源 ID 或 200 字以内的单行文字"
        }
        require(homeClass.isEmpty() || validActivityClass(homeClass)) {
            "主页 Activity 类名无效"
        }
        require(homeClass.isNotEmpty() == (buttonId.isNotEmpty() || buttonLabel.isNotEmpty())) {
            "从主页进入搜索时，需指定主页 Activity，并填写搜索按钮 ID 或名称"
        }
    }

    internal fun encode() = JSONObject().apply {
        if (editorId.isNotEmpty()) put("editorId", editorId)
        if (editorHint.isNotEmpty()) put("editorHint", editorHint)
        if (marker.isNotEmpty()) put("marker", marker)
        if (homeClass.isNotEmpty()) put("homeClass", homeClass)
        if (buttonId.isNotEmpty()) put("buttonId", buttonId)
        if (buttonLabel.isNotEmpty()) put("buttonLabel", buttonLabel)
    }

    companion object {
        private val resourceName = Regex("[A-Za-z_][A-Za-z0-9_]*")
        private val activityName = Regex("""\.?[A-Za-z_$][A-Za-z0-9_$]*(?:\.[A-Za-z_$][A-Za-z0-9_$]*)*""")
        private val fields = setOf("editorId", "editorHint", "marker", "homeClass", "buttonId", "buttonLabel")

        internal fun validActivityClass(value: String) = value.length <= 512 && activityName.matches(value)

        internal fun decode(json: JSONObject): SearchPageFillSpec {
            for (key in json.keys()) {
                require(key in fields && json.opt(key) is String) { "自动填词含有无效字段：$key" }
            }
            return SearchPageFillSpec(
                editorId = json.optString("editorId"),
                editorHint = json.optString("editorHint"),
                marker = json.optString("marker"),
                homeClass = json.optString("homeClass"),
                buttonId = json.optString("buttonId"),
                buttonLabel = json.optString("buttonLabel")
            )
        }
    }
}
