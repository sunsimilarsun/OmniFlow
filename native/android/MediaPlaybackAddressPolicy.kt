package dev.omniflow.omniflow

import okhttp3.Dns
import java.net.InetAddress
import java.net.UnknownHostException

/** Explicit Media playback/save only. Browser discovery/probes keep their separate public-only rule. */
internal object MediaPlaybackAddressPolicy {
    enum class DnsReason(val code: String, val explanation: String) {
        EMPTY("DNS_EMPTY", "域名解析没有返回地址，请检查 DNS 或代理配置"),
        REJECTED("DNS_ADDRESS_REJECTED", "域名解析指向不支持的本地或保留地址，请检查 DNS 或代理配置"),
        FAILED("DNS_FAILED", "域名解析失败，请检查 DNS 或代理配置"),
        TIMEOUT("DNS_TIMEOUT", "域名解析超时，请重试或检查 DNS、代理配置"),
        BUSY("DNS_BUSY", "域名解析繁忙，请稍后重试"),
        INTERRUPTED("DNS_INTERRUPTED", "域名解析已中断，请重试")
    }

    /** Fixed codes only: a resolver's original exception can contain the requested host. */
    class DnsFailure(val reason: DnsReason) : UnknownHostException(reason.code)

    fun dns(delegate: Dns): Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val addresses = try { delegate.lookup(hostname) }
            catch (error: DnsFailure) { throw error }
            catch (_: UnknownHostException) { throw DnsFailure(DnsReason.FAILED) }
            return checkedAnswers(hostname, addresses)
        }
    }

    fun checkedAnswers(hostname: String, addresses: List<InetAddress>): List<InetAddress> {
        if (addresses.isEmpty()) throw DnsFailure(DnsReason.EMPTY)
        if (addresses.any { !isPublicAddress(it) && !(isDomain(hostname) && isVirtualDnsAddress(it)) })
            throw DnsFailure(DnsReason.REJECTED)
        return addresses.toList()
    }

    private fun isDomain(host: String): Boolean = host.isNotBlank() && !host.contains(':') &&
        !host.all { it in '0'..'9' || it == '.' }

    // Some user-configured DNS/proxy routers return this benchmark range as virtual routing addresses.
    // This exception belongs only to domain resolution; URLs containing the literal remain rejected.
    private fun isVirtualDnsAddress(ip: InetAddress): Boolean {
        val bytes = ip.address.map { it.toInt() and 255 }
        return bytes.size == 4 && bytes[0] == 198 && bytes[1] in 18..19
    }

    fun isPublicAddress(ip: InetAddress): Boolean {
        if (ip.isAnyLocalAddress || ip.isLoopbackAddress || ip.isLinkLocalAddress || ip.isSiteLocalAddress || ip.isMulticastAddress) return false
        val b = ip.address.map { it.toInt() and 255 }
        return when (b.size) {
            4 -> {
                val a = b[0]; val c = b[1]; val d = b[2]
                a in 1..223 && a !in setOf(10, 127) && !(a == 100 && c in 64..127) &&
                    !(a == 169 && c == 254) && !(a == 172 && c in 16..31) &&
                    !(a == 192 && (c == 168 || c == 0 || c == 88 && d == 99)) &&
                    !(a == 198 && (c in 18..19 || c == 51 && d == 100)) && !(a == 203 && c == 0 && d == 113)
            }
            16 -> (b[0] and 224) == 32 && !(b[0] == 32 && b[1] == 1 && b[2] == 13 && b[3] == 184)
            else -> false
        }
    }

    fun reason(error: Throwable?): DnsReason? {
        val causes = generateSequence(error) { it.cause }.take(16).toList()
        return causes.filterIsInstance<DnsFailure>().firstOrNull()?.reason
            ?: causes.filterIsInstance<MediaTransferException>().firstNotNullOfOrNull { transfer ->
                DnsReason.entries.firstOrNull { it.code == transfer.detail }
            } ?: DnsReason.FAILED.takeIf { causes.any { it is UnknownHostException } }
    }

    fun describe(error: Throwable?): String? = reason(error)?.let { "${it.explanation}（${it.code}）" }
}
