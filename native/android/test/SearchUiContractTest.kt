package dev.omniflow.omniflow

import org.junit.Test

class SearchUiContractTest {
    @Test fun verifiedPreferencesAndTransitions() { check(SearchUiContractChecks.runAll() == 31) }
}
