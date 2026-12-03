package org.hello.reader.core.network

import okhttp3.Dns
import java.net.Inet4Address
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * SU9 / SU8: a host that counts as "home network" by NAME (e.g. nas.local, box.ts.net) must also
 * RESOLVE to a home address. Otherwise DNS rebinding, or a "local" name that resolves to the
 * public internet (e.g. a Tailscale Funnel name), could get home-network treatment. Public names
 * and IP literals resolve as usual.
 */
class HomeNameDns(private val delegate: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = delegate.lookup(hostname)
        if (!isLocalByName(hostname)) return addresses
        val home = addresses.filter { isHomeAddress(it) }
        if (home.isEmpty()) throw UnknownHostException("$hostname did not resolve to a home-network address")
        return home
    }

    companion object {
        fun isLocalByName(hostname: String): Boolean {
            val h = hostname.trim().trimEnd('.').lowercase()
            val isLiteral = h.contains(':') || NetworkPolicy.parseIpv4(h) != null
            return !isLiteral && NetworkPolicy.isLocalHost(h)
        }

        fun isHomeAddress(addr: InetAddress): Boolean {
            val literal = addr.hostAddress ?: return false
            return if (addr is Inet4Address) NetworkPolicy.isLocalHost(literal) else NetworkPolicy.isLocalHost(literal.substringBefore('%'))
        }
    }
}
