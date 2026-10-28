package dev.omniflow.omniflow

/** B1 test source only: B10 copies this into the generated Android host. */
internal object RouterOpenConfigChecks {
    fun runAll(): Int {
        var passed = 0
        fun scenario(name: String, test: () -> Unit) {
            try { test() } catch (failure: Throwable) {
                throw AssertionError("S05R: " + name, failure)
            }
            passed++
        }
        fun rejects(expected: RouterOpenError, block: () -> Unit) {
            val actual = runCatching(block).exceptionOrNull() as? RouterOpenFailure
            check(actual?.errorCode == expected)
        }

        val rule = mapOf<String, Any?>(
            "id" to "google", "name" to "Google", "alias" to "g",
            "urlTemplate" to "https://example.org/?q={query}",
            "mode" to "system", "actionType" to "url",
            "iconKey" to "globe", "enabled" to true,
        )
        val disabled = rule + mapOf(
            "id" to "bing", "name" to "Bing", "alias" to "bing",
            "enabled" to false,
        )
        val current = SearchUiPreferences(
            defaultRuleId = "bing",
            sourceIcons = mapOf("bing" to "app"),
            showSourceLabels = false,
        )
        val legacy = mapOf("schemaVersion" to 2, "rules" to listOf(rule, disabled))

        scenario("legacy rules preserve current native preference and disabled ID") {
            val v = RouterOpenConfig.fromLegacy(legacy, current)
            check(v.rules.map { it.id } == listOf("google", "bing"))
            check(!v.rules[1].enabled && !v.searchUi.showSourceLabels)
            check(v.searchUi.defaultRuleId == "bing")
        }
        scenario("canonical format roundtrip is ordered and no credentials") {
            val v = RouterOpenConfig.fromLegacy(legacy, current)
            val encoded = v.toWire()
            check(encoded.keys == setOf("format", "schemaVersion", "rules", "searchUi"))
            check((encoded["searchUi"] as Map<*, *>)["showSourceLabels"] == false)
            check(RouterOpenConfig.parse(encoded) == v)
        }
        scenario("missing showSourceLabels in old UI schema defaults true") {
            val old = current.toWire().toMutableMap().apply { remove("showSourceLabels") }
            check(SearchUiPreferences.parse(old).showSourceLabels)
        }
        scenario("icon-only switch cannot change identity or click mode") {
            val old = RouterOpenConfig.fromLegacy(legacy, current)
            val changed = old.copy(searchUi = current.copy(showSourceLabels = true))
            check(changed.rules == old.rules)
            check(changed.searchUi.defaultRuleId == old.searchUi.defaultRuleId)
            check(changed.searchUi.sourceIcons == old.searchUi.sourceIcons)
        }
        scenario("unknown top level schema and approval are rejected") {
            rejects(RouterOpenError.UNSUPPORTED_VERSION) {
                RouterOpenConfig.parse(mapOf("format" to RouterOpenConfig.FORMAT,
                    "schemaVersion" to 7, "rules" to listOf(rule),
                    "searchUi" to current.toWire()))
            }
            rejects(RouterOpenError.INVALID_FORMAT) {
                RouterOpenConfig.parse(RouterOpenConfig.fromLegacy(legacy, current).toWire() +
                    mapOf("approval" to "auto"))
            }
        }
        scenario("invalid label preference is rejected before restoring") {
            rejects(RouterOpenError.INVALID_FORMAT) {
                RouterOpenConfig.parse(
                    RouterOpenConfig.fromLegacy(legacy, current).toWire() +
                        mapOf("searchUi" to (current.toWire() +
                            mapOf("showSourceLabels" to "off")))
                )
            }
        }
        scenario("duplicate ID and case insensitive alias are rejected") {
            rejects(RouterOpenError.INVALID_RULE) {
                RouterOpenConfig.fromLegacy(mapOf(
                    "schemaVersion" to 1, "rules" to listOf(rule, rule)), current)
            }
            rejects(RouterOpenError.INVALID_RULE) {
                RouterOpenConfig.fromLegacy(mapOf(
                    "schemaVersion" to 1,
                    "rules" to listOf(rule, disabled + mapOf("alias" to "G"))),
                    current)
            }
        }
        scenario("invalid schemes are rejected") {
            for (scheme in listOf("javascript:alert(1)", "file:///tmp/test", "intent://x")) {
                rejects(RouterOpenError.INVALID_RULE) {
                    RouterOpenConfig.fromLegacy(mapOf(
                        "schemaVersion" to 1,
                        "rules" to listOf(rule + mapOf("urlTemplate" to scheme))),
                        current)
                }
            }
        }
        scenario("credentials and signature in URL query rejected") {
            for (url in listOf("https://host/?api_key=PRIVATE",
                "https://host/?authToken=PRIVATE",
                "https://host/?api%5Fkey=PRIVATE",
                "https://host/?X-Amz-Signature=SIGNED",
                "https://host/#access_token=PRIVATE",
                "https://host/path/sk-" + "A".repeat(25),
                "https://host/path/github_pat_" + "A".repeat(25))) {
                rejects(RouterOpenError.SENSITIVE_URL) {
                    RouterOpenConfig.fromLegacy(mapOf(
                        "schemaVersion" to 1,
                        "rules" to listOf(rule + mapOf("urlTemplate" to url))),
                        current)
                }
            }
        }
        scenario("selected app requires package; no fallback chain schema") {
            rejects(RouterOpenError.INVALID_RULE) {
                RouterOpenConfig.fromLegacy(mapOf(
                    "schemaVersion" to 2,
                    "rules" to listOf(rule + mapOf("mode" to "specifiedApp"))),
                    current)
            }
            rejects(RouterOpenError.INVALID_RULE) {
                RouterOpenConfig.fromLegacy(mapOf(
                    "schemaVersion" to 2,
                    "rules" to listOf(rule + mapOf("fallbackPackage" to "org.example"))),
                    current)
            }
        }
        scenario("activity action has distinct target and empty URL") {
            val activity = rule + mapOf<String, Any?>(
                "mode" to "specifiedApp", "actionType" to "activity",
                "urlTemplate" to "", "packageName" to "org.example.app",
                "targetClass" to "org.example.app.MainActivity",
            )
            check(RouterOpenConfig.fromLegacy(mapOf(
                "schemaVersion" to 2, "rules" to listOf(activity)), current)
                .rules.single().actionType == "activity")
        }
        scenario("Dart fixture mirror preserves URL activity and disabled source") {
            val mirror = listOf(
                rule + mapOf<String, Any?>(
                    "id" to "zhihu", "name" to "知乎", "alias" to "zh",
                    "urlTemplate" to "https://www.zhihu.com/search?type=content&q={query}",
                    "mode" to "system", "iconKey" to "globe"
                ),
                rule + mapOf<String, Any?>(
                    "id" to "wx_fts", "name" to "微信内搜索", "alias" to "wx",
                    "urlTemplate" to "", "mode" to "specifiedApp",
                    "actionType" to "activity", "packageName" to "com.tencent.mm",
                    "targetClass" to "com.tencent.mm.plugin.fts.ui.FTSMainUI",
                    "iconKey" to "app"
                ),
                rule + mapOf<String, Any?>(
                    "id" to "bilibili_disabled", "name" to "哔哩哔哩（停用）",
                    "alias" to "", "urlTemplate" to "bilibili://search?keyword={query}",
                    "mode" to "specifiedApp", "actionType" to "url",
                    "packageName" to "tv.danmaku.bili", "enabled" to false,
                    "iconKey" to "search"
                ),
            )
            val ui = current.copy(defaultRuleId = "wx_fts",
                scopes = SearchScopes(contacts = false, todos = false),
                sourceIcons = mapOf("wx_fts" to "app"))
            val config = RouterOpenConfig.fromLegacy(
                mapOf("schemaVersion" to 2, "rules" to mirror), ui)
            val readBack = RouterOpenConfig.parse(config.toWire())
            check(readBack == config)
            check(config.rules.map { it.id } ==
                listOf("zhihu", "wx_fts", "bilibili_disabled"))
            check(config.rules[1].actionType == "activity")
            check(config.rules[1].targetClass ==
                "com.tencent.mm.plugin.fts.ui.FTSMainUI")
            check(!config.rules[2].enabled)
            check(!config.searchUi.showSourceLabels)
            check(!config.searchUi.scopes.contacts && !config.searchUi.scopes.todos)
        }
        return passed
    }
}
