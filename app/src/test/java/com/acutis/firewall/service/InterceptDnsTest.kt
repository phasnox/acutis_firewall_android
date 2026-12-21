package com.acutis.firewall.service

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.net.Inet4Address
import java.net.Inet6Address

class InterceptDnsTest {

    @Test
    fun `every routed address is a valid literal of the right family`() {
        InterceptDns.IPV4.forEach { address ->
            assertThat(parseDnsServerAddress(address)).isInstanceOf(Inet4Address::class.java)
        }
        InterceptDns.IPV6.forEach { address ->
            assertThat(parseDnsServerAddress(address)).isInstanceOf(Inet6Address::class.java)
        }
    }

    @Test
    fun `every range has a valid address and prefix length`() {
        InterceptDns.RANGES.forEach { range ->
            val isIpv6 = range.address.contains(':')
            val maxPrefix = if (isIpv6) 128 else 32
            val expectedType = if (isIpv6) Inet6Address::class.java else Inet4Address::class.java

            assertThat(parseDnsServerAddress(range.address)).isInstanceOf(expectedType)
            assertThat(range.prefixLength).isAtLeast(1)
            assertThat(range.prefixLength).isAtMost(maxPrefix)
        }
    }

    @Test
    fun `advertised tunnel DNS servers are valid and routed`() {
        val ipv4Dns = InterceptDns.IPV4.first()
        val ipv6Dns = InterceptDns.IPV6.first()

        assertThat(InterceptDns.IPV4).contains(ipv4Dns)
        assertThat(InterceptDns.IPV6).contains(ipv6Dns)
        assertThat(parseDnsServerAddress(ipv4Dns)).isInstanceOf(Inet4Address::class.java)
        assertThat(parseDnsServerAddress(ipv6Dns)).isInstanceOf(Inet6Address::class.java)
    }

    @Test
    fun `routes contain no duplicates`() {
        assertThat(InterceptDns.IPV4).containsNoDuplicates()
        assertThat(InterceptDns.IPV6).containsNoDuplicates()
        assertThat(
            InterceptDns.RANGES.map { "${it.address}/${it.prefixLength}" },
        ).containsNoDuplicates()
    }
}
