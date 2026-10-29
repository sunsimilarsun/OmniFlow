package dev.omniflow.omniflow

/** Shared by the actual Gradle JUnit wrapper and the SDK-independent smoke run. */
internal object SearchUiContractChecks {
    fun runAll(): Int {
        var count = 0
        fun scenario(name: String, body: () -> Unit) { body(); count++; println("PASS: $name") }
        fun rejects(body: () -> Unit) {
            var rejected = false
            try { body() } catch (_: IllegalArgumentException) { rejected = true }
            check(rejected)
        }
        fun map() = SearchUiPreferences().toWire().toMutableMap()
        scenario("complete default preference round trip") {
            check(SearchUiPreferences.parse(map()) == SearchUiPreferences())
        }
        scenario("three appearance modes") {
            check(OmniThemeMode.values().map { it.wire } == listOf("light", "auto", "dark"))
            check(!OmniThemeMode.LIGHT.isDark(true)); check(OmniThemeMode.DARK.isDark(false))
            check(OmniThemeMode.AUTO.isDark(true)); check(!OmniThemeMode.AUTO.isDark(false))
        }
        scenario("unsupported theme rejected") { rejects { OmniThemeMode.parse("system") } }
        scenario("wrong schema rejected") { rejects { SearchUiPreferences.parse(map().apply { put("schemaVersion", 2) }) } }
        scenario("unknown top level fields rejected") { rejects { SearchUiPreferences.parse(map().apply { put("token", "not-a-token") }) } }
        scenario("missing and wrong theme rejected") {
            rejects { SearchUiPreferences.parse(map().apply { remove("theme") }) }
            rejects { SearchUiPreferences.parse(map().apply { put("theme", true) }) }
        }
        scenario("default source validated") {
            for (id in listOf("", " ", "x".repeat(201))) rejects { SearchUiPreferences.parse(map().apply { put("defaultRuleId", id) }) }
            rejects { SearchUiPreferences.parse(map().apply { put("defaultRuleId", 1) }) }
        }
        scenario("wrong scopes type rejected") { rejects { SearchUiPreferences.parse(map().apply { put("scopes", "all") }) } }
        scenario("missing and nonboolean scope rejected") {
            rejects { SearchUiPreferences.parse(map().apply { put("scopes", emptyMap<String, Any>()) }) }
            rejects { SearchUiPreferences.parse(map().apply { put("scopes", mapOf("apps" to 1, "contacts" to true, "calendar" to true)) }) }
        }
        scenario("unknown scope rejected") {
            rejects { SearchUiPreferences.parse(map().apply { put("scopes", mapOf("apps" to true,"contacts" to true,"calendar" to true,"mail" to true)) }) }
        }
        scenario("R3 scopes round trip and legacy schema-v1 migration") {
            val current = SearchUiPreferences(scopes = SearchScopes(
                apps = true, contacts = false, calendar = false,
                content = false, memos = true, todos = false
            ))
            check(SearchUiPreferences.parse(current.toWire()) == current)
            val legacy = map().apply {
                put("scopes", mapOf("apps" to true,
                    "contacts" to false, "calendar" to true))
            }
            val upgraded = SearchUiPreferences.parse(legacy)
            check(upgraded.scopes.content && upgraded.scopes.memos && upgraded.scopes.todos)
            val invalid = map().apply {
                put("scopes", mapOf("apps" to true, "contacts" to true,
                    "calendar" to true, "memos" to "on"))
            }
            rejects { SearchUiPreferences.parse(invalid) }
        }
        scenario("Router and Browser source label preference is optional and typed") {
            val hidden = SearchUiPreferences(showSourceLabels = false)
            check(SearchUiPreferences.parse(hidden.toWire()) == hidden)
            check(SearchUiPreferences.parse(map().apply { remove("showSourceLabels") }).showSourceLabels)
            rejects { SearchUiPreferences.parse(map().apply { put("showSourceLabels", "false") }) }
            check(!SourceDockPresentation.showTopName(false, 800))
            check(!SourceDockPresentation.showTopName(true, 360))
            check(SourceDockPresentation.showTopName(true, 440))
            check(SourceDockPresentation.dockHeightDp(false) <
                SourceDockPresentation.dockHeightDp(true))
        }
        scenario("scope filtering is deny by default for unknown kinds") {
            val s = SearchScopes(apps=false,contacts=false,calendar=true)
            check(!s.allows("app") && !s.allows("shortcut") && !s.allows("contact"))
            check(s.allows("calendar") && !s.allows("notes"))
            check(!s.allows("setting") && s.allows("calculator"))
        }
        scenario("source icons typed and bounded") {
            rejects { SearchUiPreferences.parse(map().apply { put("sourceIcons", listOf("search")) }) }
            rejects { SearchUiPreferences.parse(map().apply { put("sourceIcons", mapOf("a" to "https://remote.invalid/x")) }) }
            rejects { SearchUiPreferences.parse(map().apply { put("sourceIcons", (0..200).associate { "s$it" to "globe" }) }) }
        }
        scenario("custom icons and scopes round trip") {
            val p = SearchUiPreferences(OmniThemeMode.DARK,"bing",SearchScopes(false,true,false),mapOf("bing" to "app"))
            check(SearchUiPreferences.parse(p.toWire()) == p)
        }
        scenario("local app and icon-pack references preserve schema one") {
            val valid = listOf("globe", "app:com.example.app", "pack:com.example.icons",
                "pack:com.example.icons:custom_browser")
            val value = SearchUiPreferences(sourceIcons = valid.withIndex().associate { "r${it.index}" to it.value })
            check(SearchUiPreferences.parse(value.toWire()) == value)
            for (bad in listOf("app:", "app:com.example/app", "pack:com.example:../icon",
                "pack:com.example:@drawable/icon", "pack:com.example:icon:extra", "app:com.example:icon",
                "https://remote.invalid/icon", "pack:com.example:" + "a".repeat(129))) {
                check(SourceIconSpec.parse(bad) == null)
                rejects { SearchUiPreferences.parse(map().apply { put("sourceIcons", mapOf("x" to bad)) }) }
            }
        }
        scenario("Browser ZIP preference constructors retain their binary descriptors") {
            val parameters = SearchUiPreferences::class.java.declaredConstructors.map { constructor ->
                constructor.parameterTypes.map { it.name }
            }
            val old = listOf(OmniThemeMode::class.java.name, "java.lang.String", SearchScopes::class.java.name,
                "java.util.Map", "boolean")
            check(old in parameters)
            check(old + listOf("int", "kotlin.jvm.internal.DefaultConstructorMarker") in parameters)
        }
        scenario("configured default wins over legacy temporary") {
            check(SearchSelectionPolicy.initial("google","bing",listOf("google","bing")) == "google")
        }
        scenario("missing explicit default never silently falls back") {
            val id=SearchSelectionPolicy.initial("removed","bing",listOf("google","bing"))
            check(id=="removed" && SearchSelectionPolicy.selected(id,listOf("google","bing"))==null)
        }
        scenario("legacy selection used only before a default is configured") {
            check(SearchSelectionPolicy.initial(null,"bing",listOf("google","bing"))=="bing")
            check(SearchSelectionPolicy.initial(null,"removed",listOf("google"))=="google")
        }
        scenario("empty rules return no target") { check(SearchSelectionPolicy.initial(null,null,emptyList())==null) }
        scenario("tap and scrolling thresholds distinct") {
            check(SearchLayoutPolicy.consumesTap(3f,4f,5f))
            check(!SearchLayoutPolicy.consumesTap(6f,0f,5f))
            check(!SearchLayoutPolicy.consumesTap(0f,0f,-1f))
        }
        scenario("geometry retains separate card gaps and finite dock") {
            check(SearchLayoutPolicy.BAR_HEIGHT_DP==60 && SearchLayoutPolicy.SOURCE_HEIGHT_DP==79)
            check(SearchLayoutPolicy.RESULT_GAP_DP==10 && SearchLayoutPolicy.TOUCH_DP>=48)
        }
        scenario("opening search reveals chrome and optional action overlay") {
            check(BrowserUiState(chromeHidden=true).openSearch(true)==BrowserUiState(search=true,menu=true))
        }
        scenario("back unwinds menu then search then delegates history") {
            val a=BrowserUiState().openSearch(true)
            val b=a.back()!!; check(b.search && !b.menu)
            val c=b.back()!!; check(!c.search && c.back()==null)
        }
        scenario("ordinary scrolling hides and reveals toolbar") {
            check(BrowserUiState().scrolled(18,false).chromeHidden)
            check(!BrowserUiState(chromeHidden=true).scrolled(-13,false).chromeHidden)
            check(!BrowserUiState(chromeHidden=true).scrolled(50,true).chromeHidden)
        }
        scenario("search and menu do not hide on scrolling") {
            check(!BrowserUiState(search=true).scrolled(100,false).chromeHidden)
            check(!BrowserUiState(menu=true).scrolled(100,false).chromeHidden)
        }
        scenario("invalid gesture preferences rejected") {
            rejects { BrowserGestureSettings(distanceDp=44) };rejects { BrowserGestureSettings(edgeDp=111) }
            rejects { BrowserGestureSettings(up="shell") }
        }
        scenario("default directional mappings") {
            val g=BrowserGestureSettings();check(listOf("down","right","left","up").map(g::action)==listOf("refresh","prev","next","search"))
        }
        scenario("footer up search distinct from page scrolling") {
            val g=BrowserGestureSettings()
            check(BrowserGesturePolicy.classify(0f,-70f,true,false,false,false,false,g)=="up")
            check(BrowserGesturePolicy.classify(0f,-70f,false,true,true,true,true,g)==null)
        }
        scenario("horizontal history only on corresponding inner edge") {
            val g=BrowserGestureSettings()
            check(BrowserGesturePolicy.classify(70f,0f,false,false,true,false,true,g)=="right")
            check(BrowserGesturePolicy.classify(-70f,0f,false,false,false,true,true,g)=="left")
            check(BrowserGesturePolicy.classify(70f,0f,false,false,false,false,true,g)==null)
        }
        scenario("DOM-unverified horizontal gestures remain WebView owned") {
            check(BrowserGesturePolicy.classify(100f,0f,false,false,true,true,false,BrowserGestureSettings())==null)
        }
        scenario("down refresh requires top and clear axis") {
            val g=BrowserGestureSettings()
            check(BrowserGesturePolicy.classify(0f,70f,false,true,false,false,true,g)=="down")
            check(BrowserGesturePolicy.classify(0f,70f,false,false,false,false,true,g)==null)
            check(BrowserGesturePolicy.classify(65f,70f,false,true,true,false,true,g)==null)
        }
        scenario("subthreshold movement does not act") {
            check(BrowserGesturePolicy.classify(0f,-63f,true,false,false,false,true,BrowserGestureSettings())==null)
        }
        return count
    }
}
