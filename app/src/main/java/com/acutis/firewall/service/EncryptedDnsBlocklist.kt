package com.acutis.firewall.service

/**
 * DNS-over-HTTPS and DNS-over-TLS bootstrap hostnames that would otherwise let
 * an app bypass the on-device filter by resolving a known provider by name.
 *
 * Entries are suffix-matched through [DomainMatcher], so a hostname also blocks
 * its subdomains (for example, `dns.nextdns.io` covers
 * `<profile>.dns.nextdns.io`). Resolver endpoints that resolve to an unrouted
 * address rely on this list; ones whose address is routed are also black-holed
 * on non-port-53 traffic by [InterceptDns].
 */
internal object EncryptedDnsBlocklist {

    val DOMAINS: Set<String> = setOf(
        // Google Public DNS
        "dns.google",
        "dns.google.com",
        // Cloudflare 1.1.1.1 and Families
        "cloudflare-dns.com",
        "one.one.one.one",
        // Quad9
        "dns.quad9.net",
        "dns10.quad9.net",
        "dns11.quad9.net",
        // OpenDNS, FamilyShield and sandbox (covers doh.* subdomains)
        "doh.opendns.com",
        "familyshield.opendns.com",
        "sandbox.opendns.com",
        // AdGuard DNS (standard, family, unfiltered)
        "dns.adguard-dns.com",
        "family.adguard-dns.com",
        "unfiltered.adguard-dns.com",
        // CleanBrowsing
        "doh.cleanbrowsing.org",
        "security-filter-dns.cleanbrowsing.org",
        "adult-filter-dns.cleanbrowsing.org",
        "family-filter-dns.cleanbrowsing.org",
        // Control D
        "freedns.controld.com",
        "dns.controld.com",
        // NextDNS (covers <profile>.dns.nextdns.io)
        "dns.nextdns.io",
        // AliDNS
        "dns.alidns.com",
        // DNSPod / Tencent
        "doh.pub",
        "dot.pub",
        "dns.pub",
        // 360 Secure DNS
        "doh.360.cn",
        "dot.360.cn",
    )
}
