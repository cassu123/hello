package org.hello.reader.core.network

import okhttp3.HttpUrl
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * SU8: which addresses count as "home network" (plain http allowed with the usual notice) and
 * which need the user's explicit unencrypted-connection consent.
 *
 * Classification is by the literal host only. Nothing here ever does a DNS lookup.
 *
 * Local: private IPv4 (10/8, 172.16/12, 192.168/16), loopback (127/8, ::1), link-local
 * (169.254/16, fe80::/10), IPv6 unique-local (fc00::/7), Tailscale/CGNAT 100.64.0.0/10
 * (note: some ISPs also use 100.64/10 toward customers; accepted for Tailscale), and the
 * reserved names localhost, *.local, *.home.arpa, *.internal, *.ts.net.
 * NOT local: .lan and .home (not reserved; they could become real public domains).
 * Unusual IPv4 forms (a single decimal or hex integer like 3232235778 / 0xC0A80102) are
 * decoded before classifying; anything unparseable is treated as public (fail-safe).
 */
object NetworkPolicy {

    private val LOCAL_SUFFIXES = listOf(".local", ".home.arpa", ".internal", ".ts.net", ".localhost")

    /** True when [url] is plain http to a non-home address, so the user must consent first. */
    fun requiresConsent(url: HttpUrl): Boolean = !url.isHttps && !isLocalHost(url.host)

    fun isLocalHost(rawHost: String): Boolean {
        val host = rawHost.trim().trimEnd('.').removePrefix("[").removeSuffix("]").lowercase()
        if (host.isEmpty()) return false
        if (host == "localhost" || LOCAL_SUFFIXES.any { host.endsWith(it) }) return true
        if (host.contains(':')) return isLocalIpv6(host)
        val ipv4 = parseIpv4(host) ?: return false
        return isLocalIpv4(ipv4)
    }

    /** Dotted quad, or a single decimal / 0x-hex 32-bit integer. Null if not an IPv4 literal. */
    internal fun parseIpv4(host: String): Long? {
        val parts = host.split('.')
        if (parts.size == 4) {
            var value = 0L
            for (p in parts) {
                if (p.isEmpty() || p.length > 3 || !p.all { it.isDigit() }) return null
                val n = p.toInt()
                if (n > 255) return null
                value = (value shl 8) or n.toLong()
            }
            return value
        }
        if (parts.size == 1) {
            val n = when {
                host.startsWith("0x") -> host.drop(2).toLongOrNull(16)
                host.all { it.isDigit() } -> host.toLongOrNull()
                else -> null
            } ?: return null
            return n.takeIf { it in 0L..0xFFFFFFFFL }
        }
        return null
    }

    private fun inRange(ip: Long, base: Long, prefix: Int): Boolean {
        val mask = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        return (ip and mask) == (base and mask)
    }

    private fun ip(a: Int, b: Int, c: Int, d: Int): Long =
        (a.toLong() shl 24) or (b.toLong() shl 16) or (c.toLong() shl 8) or d.toLong()

    internal fun isLocalIpv4(ip: Long): Boolean =
        inRange(ip, ip(10, 0, 0, 0), 8) ||
            inRange(ip, ip(172, 16, 0, 0), 12) ||
            inRange(ip, ip(192, 168, 0, 0), 16) ||
            inRange(ip, ip(127, 0, 0, 0), 8) ||
            inRange(ip, ip(169, 254, 0, 0), 16) ||
            inRange(ip, ip(100, 64, 0, 0), 10)

    private fun isLocalIpv6(host: String): Boolean {
        // Only IPv6 literals reach here (they contain ':'); InetAddress parses literals without DNS.
        val addr = try {
            InetAddress.getByName(host)
        } catch (_: Exception) {
            return false
        }
        return when (addr) {
            is Inet6Address -> {
                val b0 = addr.address[0].toInt() and 0xFF
                addr.isLoopbackAddress || addr.isLinkLocalAddress || (b0 and 0xFE) == 0xFC
            }
            is Inet4Address -> { // IPv4-mapped (::ffff:a.b.c.d) comes back as Inet4Address
                val b = addr.address
                isLocalIpv4(ip(b[0].toInt() and 0xFF, b[1].toInt() and 0xFF, b[2].toInt() and 0xFF, b[3].toInt() and 0xFF))
            }
            else -> false
        }
    }
}
