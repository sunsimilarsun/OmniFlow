package dev.omniflow.omniflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserAbpRulesTest {
    private fun parsed(vararg rules: String): BrowserAbpRules.Compiled {
        val result = BrowserAbpRules.compile(rules.joinToString("\n"))
        assertEquals(null, result.fatalError)
        return result.compiled
    }

    @Test fun hostBoundaryAndMainDocument() {
        val rules = parsed("||ads.example.com^")
        assertEquals(BrowserAbpRules.Decision.BLOCK,
            rules.decide("https://news.example.net", "https://ads.example.com/slot.js", false))
        assertEquals(BrowserAbpRules.Decision.BLOCK,
            rules.decide("https://news.example.net", "https://sub.ads.example.com/slot.js", false))
        assertEquals(BrowserAbpRules.Decision.NONE,
            rules.decide("https://news.example.net", "https://notads.example.com/slot.js", false))
        assertEquals(BrowserAbpRules.Decision.NONE,
            rules.decide("https://news.example.net", "https://ads.example.com/", true))
    }

    @Test fun exceptionsOutrankBlockingIndependentOfOrdering() {
        val list = parsed("@@||ads.example.com/needed.js", "||ads.example.com^")
        assertEquals(BrowserAbpRules.Decision.ALLOW,
            list.decide("https://example.org", "https://ads.example.com/needed.js", false))
        assertEquals(BrowserAbpRules.Decision.BLOCK,
            list.decide("https://example.org", "https://ads.example.com/other.js", false))
    }

    @Test fun siteDomainIncludeAndExclude() {
        val list = parsed("||ads.example.com^\$domain=news.site|~shop.news.site")
        assertEquals(BrowserAbpRules.Decision.BLOCK,
            list.decide("https://news.site/article", "https://ads.example.com/ad", false))
        assertEquals(BrowserAbpRules.Decision.NONE,
            list.decide("https://shop.news.site", "https://ads.example.com/ad", false))
        assertEquals(BrowserAbpRules.Decision.NONE,
            list.decide("https://different.site", "https://ads.example.com/ad", false))
    }

    @Test fun thirdPartyAndOwnDomain() {
        val list = parsed("||ads.third.test^\$third-party")
        assertEquals(BrowserAbpRules.Decision.BLOCK,
            list.decide("https://portal.other.test", "https://ads.third.test/ad.js", false))
        assertEquals(BrowserAbpRules.Decision.NONE,
            list.decide("https://ads.third.test", "https://ads.third.test/ad.js", false))
    }

    @Test fun unrelatedCoUkDomainsAreThirdParty() {
        val rules = parsed("||ads.shop.co.uk^\\$third-party")
        assertEquals(BrowserAbpRules.Decision.BLOCK,
            rules.decide("https://news.co.uk/article",
                "https://ads.shop.co.uk/track.js", false))
        assertEquals(BrowserAbpRules.Decision.NONE,
            rules.decide("https://shop.co.uk",
                "https://ads.shop.co.uk/track.js", false))
        assertEquals(BrowserAbpRules.Decision.BLOCK,
            rules.decide("https://reader.example.com.cn",
                "https://ads.shop.co.uk/track.js", false))
    }

    @Test fun pathPrefixAndWildcards() {
        val list = parsed("||cdn.example.org/banner*", "||cdn.example.org/tracker.js")
        assertEquals(BrowserAbpRules.Decision.BLOCK,
            list.decide("https://news.site", "https://cdn.example.org/banner/a.jpg", false))
        assertEquals(BrowserAbpRules.Decision.NONE,
            list.decide("https://news.site", "https://cdn.example.org/normal.png", false))
    }

    @Test fun cosmeticExceptionsAndSafeSyntax() {
        val list = parsed(
            "##.sponsored", "news.site##div.ad-banner",
            "news.site#@#div.ad-banner",
            "news.site##body", "news.site##div:has(.advert)"
        )
        val selectors = list.selectors("https://news.site/article")
        assertTrue(selectors.contains(".sponsored"))
        assertFalse(selectors.contains("div.ad-banner"))
        assertFalse(selectors.contains("body"))
        assertEquals(3, list.supported)
        assertEquals(2, list.skipped)
        assertTrue(list.cosmeticExceptions("https://news.site").contains("div.ad-banner"))
    }

    @Test fun unknownModifiersNeverApproximate() {
        val list = parsed(
            "||ads.example.com^\$script",
            "||ads.example.com^\$redirect=empty",
            "||ads.example.com^\$important",
            "/regex/",
            "example.org##+js(noopFunc)",
            "||safe.example.com^"
        )
        assertEquals(1, list.supported)
        assertEquals(5, list.skipped)
        assertEquals(BrowserAbpRules.Decision.NONE,
            list.decide("https://news.site", "https://ads.example.com/ad.js", false))
    }

    @Test fun malformedEmptyModifiersAreSkipped() {
        val list = parsed(
            "||ads.bad.example^\\$",
            "||ads.bad.example^\\$domain=",
            "||cdn.good.example^"
        )
        assertEquals(1, list.supported)
        assertEquals(2, list.skipped)
        assertEquals(BrowserAbpRules.Decision.NONE,
            list.decide("https://news.example.com",
                "https://ads.bad.example/pixel", false))
        assertEquals(BrowserAbpRules.Decision.BLOCK,
            list.decide("https://news.example.com",
                "https://cdn.good.example/file", false))
    }

    @Test fun emptyAndFileSizeLimit() {
        assertEquals(0, parsed("! comment", "[Adblock Plus 2.0]").supported)
        val oversize = "!".repeat(BrowserAbpRules.MAX_BYTES + 1)
        assertTrue(BrowserAbpRules.compile(oversize).fatalError != null)
    }
}
