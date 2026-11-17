package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Integration of the actual stores used by the fixture; no latency assertions or mocked validators. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SearchPerfConfigurationContractTest {
    @Test fun isolatedFixtureCanPersistAndReadItsRequiredSettings() {
        val worker = Executors.newSingleThreadExecutor()
        try {
            worker.submit(Callable {
                val context = RuntimeEnvironment.getApplication()
                // This contract caused the device setup failure. Preserve it instead of weakening production.
                assertThrows(IllegalArgumentException::class.java) {
                    NativeRouteStore.save(context, emptyList())
                }
                val source = NativeRouteStore.defaults().first { it.id == "google" }
                NativeRouteStore.save(context, listOf(source))
                val savedSources = NativeRouteStore.loadAll(context)
                assertEquals(listOf(source), savedSources)
                assertTrue(savedSources.single().enabled)

                val preferences = SearchUiPreferences(defaultRuleId = source.id,
                    scopes = SearchScopes(apps = true))
                OmniUiPreferences.write(context, preferences)
                val savedPreferences = OmniUiPreferences.read(context)
                assertEquals(preferences, savedPreferences)
                assertTrue(savedSources.any { it.id == savedPreferences.defaultRuleId && it.enabled })

                // Match a fresh perftest installation. The runner does not first enable history.
                // Repeated AtomicFile replacement on a Windows host is a separate platform probe.
                val initialHistory = SearchHistoryStore.load(context)
                assertFalse(initialHistory.enabled)
                assertTrue(initialHistory.rows.isEmpty())
                SearchHistoryStore.setEnabled(context, false)
                val history = SearchHistoryStore.load(context)
                assertEquals(initialHistory, history)
                assertFalse(history.enabled)
                assertTrue(history.rows.isEmpty())

                val display = SearchDisplayOptions(keyboard = false, material = "balanced",
                    textScale = 1f, reduceMotion = true)
                SearchDisplayOptions.update(context) { display }
                assertEquals(display, SearchDisplayOptions.read(context))
                assertTrue(SearchAppChoices.load(context).isEmpty())
            }).get(15, TimeUnit.SECONDS)
        } finally {
            worker.shutdownNow()
        }
    }
}
