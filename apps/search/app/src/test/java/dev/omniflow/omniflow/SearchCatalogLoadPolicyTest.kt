package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class SearchCatalogLoadPolicyTest {
    @Test fun enteringReturningFilteringAndSavingDoNotRunExperimentalDiscovery() {
        var scans = 0
        repeat(5) { assertNull(SearchCatalogLoadPolicy.discovery(false) { ++scans }) }
        assertEquals(0, scans)
        assertEquals(1, SearchCatalogLoadPolicy.discovery(true) { ++scans })
        assertNull(SearchCatalogLoadPolicy.discovery(false) { ++scans })
        assertEquals(1, scans)
    }

    @Test fun explicitDiscoveryFailureIsNotReportedAsAnEmptySuccessfulScan() {
        assertThrows(IllegalStateException::class.java) {
            SearchCatalogLoadPolicy.discovery(true) { error("provider unavailable") }
        }
        assertNull(SearchCatalogLoadPolicy.discovery(false) { error("must not enumerate") })
    }

    @Test fun copySeparatesLoadingSavedReferencesFromExperimentalDiscovery() {
        assertTrue(SearchCatalogLoadPolicy.summary(true, false, false).contains("已保存"))
        assertFalse(SearchCatalogLoadPolicy.summary(true, false, false).contains("正在实验发现"))
        assertTrue(SearchCatalogLoadPolicy.summary(true, true, false).contains("正在实验发现"))
        assertTrue(SearchCatalogLoadPolicy.summary(false, false, false).contains("尚未扫描"))
        assertTrue(SearchCatalogLoadPolicy.summary(false, false, true).contains("候选仍须验证"))
    }
}
