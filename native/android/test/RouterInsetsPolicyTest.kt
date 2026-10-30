package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class RouterInsetsPolicyTest {
    private val zero = RouterInsetsPolicy.Edges(0,0,0,0)

    @Test fun legacyAlreadyResizedWindowsDoNotReceiveManualImePadding() {
        for(sdk in 24..34) assertNull(RouterInsetsPolicy.padding(sdk,
            RouterInsetsPolicy.Edges(0,24,0,24),RouterInsetsPolicy.Edges(0,0,0,300)))
    }

    @Test fun statusCutoutAndNavigationEdgesRemainAvailable() {
        val bars=RouterInsetsPolicy.Edges(0,46,0,24)
        assertEquals(bars,RouterInsetsPolicy.padding(35,bars,zero))
    }

    @Test fun landscapeCutoutsAndSideNavigationAreNotDropped() {
        val bars=RouterInsetsPolicy.Edges(48,0,36,0)
        assertEquals(bars,RouterInsetsPolicy.padding(36,bars,zero))
    }

    @Test fun edgeToEdgeImeUsesMaximumInsteadOfAddingNavigationAgain() {
        val bars=RouterInsetsPolicy.Edges(0,24,0,24)
        val ime=RouterInsetsPolicy.Edges(0,0,0,300)
        val expected=RouterInsetsPolicy.Edges(0,24,0,300)
        repeat(5) { assertEquals(expected,RouterInsetsPolicy.padding(35,bars,ime)) }
        assertEquals(bars,RouterInsetsPolicy.padding(35,bars,zero))
    }

    @Test fun floatingImeDoesNotInventAKeyboardInset() {
        assertEquals(RouterInsetsPolicy.Edges(0,24,0,18),
            RouterInsetsPolicy.padding(35,RouterInsetsPolicy.Edges(0,24,0,18),zero))
    }
}
