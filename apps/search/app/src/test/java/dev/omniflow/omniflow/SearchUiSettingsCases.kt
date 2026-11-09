package dev.omniflow.omniflow

/** Exact production icon policy and parser checks; these do not render Android UI. */
internal object SearchUiSettingsCases {
    fun runAll(report: (String) -> Unit): Int {
        var count = 0
        fun test(name: String, action: () -> Unit) { action(); count++; report("PASS $name") }
        fun reject(action: () -> Unit) { check(runCatching(action).isFailure) }
        test("fixed controls and six categories have stable disjoint keys") {
            check(SearchButtonIconPolicy.controls.size == 4 && SearchButtonIconPolicy.categories.size == 6)
            check(SearchButtonIconPolicy.targets.size == 10)
        }
        test("removed permission icons remain readable without appearing in the editor") {
            val oldIcons = SearchButtonIconPolicy.targets.keys.associateWith { "search" } +
                mapOf("button:assistant" to "app:org.example.icons", "button:root" to "grid")
            check(SearchButtonIconPolicy.validate(oldIcons) == oldIcons)
            check("button:assistant" !in SearchButtonIconPolicy.targets)
            check("button:root" !in SearchButtonIconPolicy.targets)
            val edited = SearchButtonIconPolicy.changed(oldIcons, "button:menu", "search", "grid")
            check(edited["button:assistant"] == "app:org.example.icons" && edited["button:root"] == "grid")
            reject { SearchButtonIconPolicy.changed(oldIcons, "button:root", "grid", "search") }
        }
        SearchButtonIconPolicy.targets.keys.forEach { key ->
            test("each button can select and restore an app icon: $key") {
                val result = SearchButtonIconPolicy.changed(emptyMap(), key, null, "app:org.example.icons")
                check(result[key] == "app:org.example.icons")
                check(SearchButtonIconPolicy.changed(result, key, result[key], null).isEmpty())
            }
        }
        SearchUiPreferences.iconNames.forEach { glyph ->
            test("existing source glyph accepted: $glyph") {
                check(SearchButtonIconPolicy.validate(mapOf("button:menu" to glyph))["button:menu"] == glyph)
            }
        }
        listOf("file:///tmp/icon", "content://private/icon", "https://remote/icon.png", "intent://open",
            "app:missing", "app:org.example:extra", "pack:org.example", "pack:org.example:../../icon", "").forEach { bad ->
            test("reject invalid or target-dependent control icon $bad") {
                reject { SearchButtonIconPolicy.validate(mapOf("button:menu" to bad)) }
            }
        }
        test("explicit icon-pack resource allowed, no arbitrary file") {
            check(SearchButtonIconPolicy.validate(mapOf("button:menu" to "pack:org.example:ic_home")).isNotEmpty())
        }
        test("unknown action key rejected") {
            reject { SearchButtonIconPolicy.changed(emptyMap(), "run:shell", null, "search") }
        }
        test("stale edit cannot override changed icon") {
            reject { SearchButtonIconPolicy.changed(mapOf("button:menu" to "bing"), "button:menu", "google", "app:org.example") }
        }
        test("unrelated button values survive mutation") {
            val original = mapOf("button:menu" to "google", "category:all" to "bing")
            val changed = SearchButtonIconPolicy.changed(original, "button:menu", "google", "search")
            check(changed["category:all"] == "bing" && original["button:menu"] == "google")
        }
        test("over-limit input is rejected without losing external payload") {
            val raw = List(30) { "词$it" }.joinToString(" ")
            val result = SearchQueryParser.parse(raw)
            check(result.terms.isEmpty() && result.error != null && result.text == raw)
        }
        test("sixteen local terms remain valid") {
            val parsed = SearchQueryParser.parse(List(16) { "词$it" }.joinToString(" "))
            check(parsed.terms.size == 16 && parsed.error == null)
        }
        test("source alias payload kept when too long for local tokenization") {
            val raw = List(20) { "word$it" }.joinToString(" ")
            val parsed = SearchQueryParser.parse("g $raw", mapOf("g" to "google"))
            check(parsed.sourceId == "google" && parsed.text == raw && parsed.error != null)
        }
        return count
    }
}
