package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class SearchPermissionPolicyTest {
    @Test fun firstRequestDoesNotMistakeMissingRationaleForPermanentDenial() {
        assertEquals(SearchPermissionPolicy.Action.REQUEST, SearchPermissionPolicy.action(false, false, false))
    }

    @Test fun ordinaryDenialStillAllowsAUserInitiatedRequest() {
        assertEquals(SearchPermissionPolicy.Action.REQUEST, SearchPermissionPolicy.action(false, true, true))
    }

    @Test fun repeatedDenialRoutesToSettingsInsteadOfARequestThatCannotDisplay() {
        assertEquals(SearchPermissionPolicy.Action.OPEN_SETTINGS, SearchPermissionPolicy.action(false, true, false))
    }

    @Test fun actualGrantOverridesEveryRememberedDenialState() {
        for (asked in listOf(false, true)) for (rationale in listOf(false, true)) {
            assertEquals(SearchPermissionPolicy.Action.ENABLE, SearchPermissionPolicy.action(true, asked, rationale))
        }
    }

    @Test fun clearedRequestHistoryAllowsRequestAfterGrantIsRevoked() {
        assertEquals(SearchPermissionPolicy.Action.ENABLE, SearchPermissionPolicy.action(true, true, false))
        // Production clears only the request-history flag after observing an actual grant.
        assertEquals(SearchPermissionPolicy.Action.REQUEST, SearchPermissionPolicy.action(false, false, false))
    }

    @Test fun explicitNavigationIsConsumedBeforeAnyReturnOrResume() {
        for (target in listOf("assistant", "root")) {
            val pending = SearchAuthorizationRequest(target)
            assertEquals(target, pending.consume())
            repeat(3) { assertNull(pending.consume()) }
        }
    }

    @Test fun restoredNavigationNeverReplaysPrivilegeRequests() {
        for (target in listOf("assistant", "root")) {
            assertNull(SearchAuthorizationRequest(target, restored = true).consume())
        }
    }

    @Test fun openingDetailsAndUnknownActionsNeverRequestAuthorization() {
        for (target in listOf(null, "", "contacts", "run:shell")) {
            assertNull(SearchAuthorizationRequest(target).consume())
        }
    }

    @Test fun aNewExplicitClickRemainsAllowedAfterAConsumedOrRestoredAction() {
        assertNull(SearchAuthorizationRequest("assistant", restored = true).consume())
        assertEquals("assistant", SearchAuthorizationRequest("assistant").consume())
    }

    @Test fun restoredPermissionContextCannotChangeToAnUnrelatedPermission() {
        assertEquals("contacts", SearchPermissionPolicy.dataKey("contacts"))
        assertEquals("calendar", SearchPermissionPolicy.dataKey("calendar"))
        assertNull(SearchPermissionPolicy.dataKey("root"))
        assertNull(SearchPermissionPolicy.dataKey(null))
    }
}
