package dev.omniflow.omniflow

import okhttp3.Dns
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException

/** Synthetic DNS answers only: no real page, resolver, proxy or video is contacted. */
class MediaPlaybackAddressPolicyTest {
    private fun ip(value: String) = InetAddress.getByName(value)
    private fun rejected(reason: MediaPlaybackAddressPolicy.DnsReason, action: () -> Unit) {
        try { action(); fail("Expected ${reason.code}") }
        catch (error: MediaPlaybackAddressPolicy.DnsFailure) { assertEquals(reason, error.reason) }
    }

    @Test fun virtualProxyRangeIsAllowedOnlyAsADomainDnsAnswer() {
        for (value in listOf("198.18.0.0", "198.18.8.9", "198.19.255.255")) {
            val address = ip(value)
            assertEquals(listOf(address), MediaPlaybackAddressPolicy.checkedAnswers("video.example.test", listOf(address)))
            assertFalse(MediaPlaybackAddressPolicy.isPublicAddress(address))
            for (literal in listOf(value, "$value.", "::ffff:$value"))
                rejected(MediaPlaybackAddressPolicy.DnsReason.REJECTED) {
                    MediaPlaybackAddressPolicy.checkedAnswers(literal, listOf(address))
                }
        }
    }

    @Test fun localAndUnrelatedReservedAnswersRemainRejectedIncludingMixedAnswerSets() {
        for (value in listOf("0.0.0.0", "10.1.2.3", "127.0.0.1", "169.254.169.254", "172.16.0.1",
            "192.168.1.1", "100.64.0.1", "192.0.2.1", "198.51.100.1", "203.0.113.1", "224.0.0.1",
            "255.255.255.255", "::1", "fe80::1", "fd00::1", "2001:db8::1")) {
            val rejectedAddress = ip(value)
            assertFalse(value, MediaPlaybackAddressPolicy.isPublicAddress(rejectedAddress))
            for (answers in listOf(listOf(rejectedAddress), listOf(ip("198.18.8.9"), rejectedAddress),
                listOf(ip("8.8.8.8"), rejectedAddress))) {
                rejected(MediaPlaybackAddressPolicy.DnsReason.REJECTED) {
                    MediaPlaybackAddressPolicy.checkedAnswers("video.example.test", answers)
                }
            }
        }
    }

    @Test fun existingPublicAddressesAndAnswerOrderingArePreserved() {
        val answers = listOf(ip("8.8.8.8"), ip("198.18.8.9"), ip("2606:4700:4700::1111"))
        assertEquals(answers, MediaPlaybackAddressPolicy.checkedAnswers("video.example.test", answers))
        assertTrue(MediaPlaybackAddressPolicy.isPublicAddress(answers.first()))
        assertTrue(MediaPlaybackAddressPolicy.isPublicAddress(answers.last()))
        assertEquals(listOf(answers.first()), MediaPlaybackAddressPolicy.checkedAnswers("8.8.8.8", listOf(answers.first())))
    }

    @Test fun resolverErrorsAndUserFeedbackKeepCodesWithoutLeakingHostOrCredentials() {
        val secret = "video.example.test?signature=not-for-diagnostics"
        val dns = MediaPlaybackAddressPolicy.dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = throw UnknownHostException(secret)
        })
        rejected(MediaPlaybackAddressPolicy.DnsReason.FAILED) { dns.lookup("video.example.test") }
        rejected(MediaPlaybackAddressPolicy.DnsReason.EMPTY) {
            MediaPlaybackAddressPolicy.checkedAnswers("video.example.test", emptyList())
        }
        for (reason in MediaPlaybackAddressPolicy.DnsReason.entries) {
            val original = MediaPlaybackAddressPolicy.DnsFailure(reason)
            val wrapped = IOException(secret, original)
            val message = MediaUiErrors.describe(wrapped)
            assertTrue(message.contains(reason.code))
            assertFalse(message.contains(secret))
            assertEquals(message, MediaUiErrors.describe(MediaTransferException(reason.code)))
            assertEquals(reason, MediaPlaybackAddressPolicy.reason(wrapped))
        }
    }
}
