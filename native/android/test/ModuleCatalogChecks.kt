package dev.omniflow.omniflow

/** Pure Kotlin checks, runnable without Android or Flutter. */
internal object ModuleCatalogChecks {
    fun runAll(): Int {
        var checks = 0
        fun checkCase(condition: Boolean) {
            check(condition)
            checks++
        }
        val catalog = ModuleCatalog.modules
        checkCase(catalog.map { it.id }.distinct().size == catalog.size)
        checkCase(catalog.all { it.id.matches(Regex("[a-z][a-z0-9_]*")) })
        checkCase(catalog.all { it.capabilities.isNotEmpty() })
        checkCase(catalog.count { it.canDisable } == 1)
        checkCase(ModuleCatalog.find(ModuleCatalog.BROWSER)?.canDisable == true)
        checkCase(ModuleCatalog.find("core") == null)
        checkCase(ModuleCatalog.isEnabled(ModuleCatalog.BROWSER, emptySet()))
        val off = ModuleCatalog.change(emptySet(), "browser", false)
        checkCase(off == setOf("browser"))
        checkCase(!ModuleCatalog.isEnabled("browser", off))
        checkCase(!ModuleCatalog.hasCapability("web.open", off))
        checkCase(ModuleCatalog.hasCapability("feeds.read", off))
        checkCase(ModuleCatalog.isEnabled("rss", off))
        checkCase(ModuleCatalog.change(off, "browser", false) == off)
        checkCase(ModuleCatalog.change(off, "browser", true).isEmpty())
        checkCase(ModuleCatalog.sanitizedDisabled(setOf("browser", "stale", "rss")) == off)
        checkCase(!ModuleCatalog.isEnabled("invalid", emptySet()))
        val wire = catalog.first().toWire(false)
        checkCase(wire["installed"] == true)
        checkCase(wire["delivery"] == "built_in")
        checkCase(wire["enabled"] == false)
        checkCase(wire["canDisable"] == true)
        for ((id, state) in listOf(
            "missing" to false, "core" to false, "rss" to false,
            "media" to false, "home" to false, "ai" to false,
            "todo" to false, "notes" to false, "actions" to false
        )) {
            checkCase(runCatching { ModuleCatalog.change(off, id, state) }.isFailure)
        }
        checkCase(runCatching { ModuleCatalog.change(off, "browser", null) }.isFailure)
        checkCase(catalog.all { ModuleCatalog.isEnabled(it.id, off) == (it.id != "browser") })
        val signedIds = catalog.mapTo(linkedSetOf()) { it.id }
        val signedOff = ModuleCatalog.change(off, "todo", false, signedIds)
        checkCase(signedOff == setOf("browser", "todo"))
        checkCase(!ModuleCatalog.isEnabled("todo", signedOff, signedIds))
        checkCase(ModuleCatalog.isEnabled("todo", signedOff)) // Unguarded full host never gets a fake switch.
        checkCase(ModuleCatalog.change(signedOff, "todo", true, signedIds) == off)
        return checks
    }
}
