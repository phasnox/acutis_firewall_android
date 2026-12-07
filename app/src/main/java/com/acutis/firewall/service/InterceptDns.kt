package com.acutis.firewall.service

/**
 * The public resolvers the tunnel routes into itself.
 *
 * A DNS filter can only act on queries it sees. The framework resolver is
 * captured by advertising a tunnel DNS server, but an app that carries its own
 * resolver address bypasses that entirely, so the well-known public addresses are
 * routed in as well: an app hardcoding one of them now has its queries filtered.
 *
 * Nothing here is a catch-all. Encrypted DNS to any other endpoint (DoH on 443,
 * DoT on 853), a private resolver, and hardcoded IP addresses stay outside the
 * tunnel, because routing them would need a full tunnel with a packet forwarder.
 * The device's own resolvers are deliberately absent too: they are usually the
 * gateway, and a DNS-only tunnel drops every other port it routes, which would
 * black-hole the router's admin page and captive portals.
 */
internal object InterceptDns {

    val IPV4: List<String> = listOf(
        // Google
        "8.8.8.8",
        "8.8.4.4",
        // Cloudflare
        "1.1.1.1",
        "1.0.0.1",
        // Quad9
        "9.9.9.9",
        "149.112.112.112",
        // OpenDNS
        "208.67.222.222",
        "208.67.220.220",
    )

    val IPV6: List<String> = listOf(
        // Google
        "2001:4860:4860::8888",
        "2001:4860:4860::8844",
        // Cloudflare
        "2606:4700:4700::1111",
        "2606:4700:4700::1001",
        // Quad9
        "2620:fe::fe",
        "2620:fe::9",
        // OpenDNS
        "2620:119:35::35",
        "2620:119:53::53",
    )
}
