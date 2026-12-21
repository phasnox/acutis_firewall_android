package com.acutis.firewall.service

/**
 * The public DNS resolver addresses the tunnel routes into itself.
 *
 * A DNS filter can only act on queries it sees. The framework resolver is
 * captured by advertising a tunnel DNS server, but an app that carries its own
 * resolver address bypasses that entirely, so the well-known public addresses are
 * routed in as well: an app hardcoding one of them now has its queries filtered.
 *
 * Single addresses are used where the resolver is a fixed anycast IP. Ranges are
 * used where the provider encodes a per-profile or per-filter configuration in
 * the address (NextDNS IPv6, Control D's anycast blocks).
 *
 * Encrypted DNS to a routed address (DoH on 443, DoT on 853) fails rather than
 * slipping past, because the tunnel only answers port 53. Encrypted DNS whose
 * hostname resolves to an unrouted address is covered by [EncryptedDnsBlocklist].
 * Private resolvers and hardcoded site IP addresses stay outside the tunnel,
 * because routing them would need a full tunnel with a packet forwarder. The
 * device's own resolvers are deliberately absent too: they are usually the
 * gateway, and a DNS-only tunnel drops every other port it routes, which would
 * black-hole the router's admin page and captive portals.
 */
internal object InterceptDns {

    /** A routed provider range. */
    data class Range(val address: String, val prefixLength: Int)

    val IPV4: List<String> = listOf(
        // Google Public DNS
        "8.8.8.8",
        "8.8.4.4",
        // Cloudflare 1.1.1.1 (standard, malware, malware + adult)
        "1.1.1.1",
        "1.0.0.1",
        "1.1.1.2",
        "1.0.0.2",
        "1.1.1.3",
        "1.0.0.3",
        // Quad9 (standard, secured, secured with ECS)
        "9.9.9.9",
        "149.112.112.112",
        "9.9.9.10",
        "149.112.112.10",
        "9.9.9.11",
        "149.112.112.11",
        // OpenDNS (standard, FamilyShield, sandbox)
        "208.67.222.222",
        "208.67.220.220",
        "208.67.222.123",
        "208.67.220.123",
        "208.67.222.2",
        "208.67.220.2",
        // AdGuard DNS (standard, family, unfiltered)
        "94.140.14.14",
        "94.140.15.15",
        "94.140.14.15",
        "94.140.15.16",
        "94.140.14.140",
        "94.140.14.141",
        // CleanBrowsing (security, adult, family)
        "185.228.168.9",
        "185.228.169.9",
        "185.228.168.10",
        "185.228.169.11",
        "185.228.168.168",
        "185.228.169.168",
        // NextDNS anycast
        "45.90.28.0",
        "45.90.30.0",
        // AliDNS
        "223.5.5.5",
        "223.6.6.6",
        // DNSPod Public DNS, plus its DoH/DoT-only addresses
        "119.29.29.29",
        "119.28.28.28",
        "1.12.12.12",
        "120.53.53.53",
        // Baidu Public DNS
        "180.76.76.76",
        // 360 Secure DNS
        "101.226.4.6",
        "218.30.118.6",
        "123.125.81.6",
        "140.207.198.6",
    )

    val IPV6: List<String> = listOf(
        // Google Public DNS
        "2001:4860:4860::8888",
        "2001:4860:4860::8844",
        // Cloudflare 1.1.1.1 (standard, malware, malware + adult)
        "2606:4700:4700::1111",
        "2606:4700:4700::1001",
        "2606:4700:4700::1112",
        "2606:4700:4700::1002",
        "2606:4700:4700::1113",
        "2606:4700:4700::1003",
        // Quad9 (standard, secured, secured with ECS)
        "2620:fe::fe",
        "2620:fe::9",
        "2620:fe::10",
        "2620:fe::fe:10",
        "2620:fe::11",
        "2620:fe::fe:11",
        // OpenDNS (standard, FamilyShield, sandbox)
        "2620:119:35::35",
        "2620:119:53::53",
        "2620:119:35::123",
        "2620:119:53::123",
        "2620:0:ccc::2",
        "2620:0:ccd::2",
        // AdGuard DNS (standard, family, unfiltered)
        "2a10:50c0::ad1:ff",
        "2a10:50c0::ad2:ff",
        "2a10:50c0::bad1:ff",
        "2a10:50c0::bad2:ff",
        "2a10:50c0::1:ff",
        "2a10:50c0::2:ff",
        // CleanBrowsing (security, adult, family)
        "2a0d:2a00:1::2",
        "2a0d:2a00:2::2",
        "2a0d:2a00:1::1",
        "2a0d:2a00:2::1",
        "2a0d:2a00:1::",
        "2a0d:2a00:2::",
        // AliDNS
        "2400:3200::1",
        "2400:3200:baba::1",
        // DNSPod Public DNS
        "2402:4e00::",
        "2402:4e00:1::",
        // Baidu Public DNS
        "2400:da00::6666",
    )

    val RANGES: List<Range> = listOf(
        // Control D: these ranges are DNS-only on ports 53, 853 and 443.
        Range("76.76.2.0", 24),
        Range("76.76.10.0", 24),
        Range("2606:1a40::", 48),
        Range("2606:1a40:1::", 48),
        // NextDNS encodes the profile in its IPv6 anycast address, so single
        // host routes would miss per-profile addresses.
        Range("2a07:a8c0::", 32),
        Range("2a07:a8c1::", 32),
    )
}
