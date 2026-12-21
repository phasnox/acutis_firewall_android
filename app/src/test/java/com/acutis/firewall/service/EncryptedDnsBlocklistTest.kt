package com.acutis.firewall.service

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class EncryptedDnsBlocklistTest {

    @Test
    fun `blocks known DoH and DoT endpoints and their subdomains`() {
        val blocked = EncryptedDnsBlocklist.DOMAINS

        assertThat(DomainMatcher.matches("dns.google", blocked)).isTrue()
        assertThat(DomainMatcher.matches("dns.google.com", blocked)).isTrue()
        assertThat(DomainMatcher.matches("dns.google.com.", blocked)).isTrue()
        assertThat(DomainMatcher.matches("chrome.cloudflare-dns.com", blocked)).isTrue()
        assertThat(DomainMatcher.matches("security.cloudflare-dns.com", blocked)).isTrue()
        assertThat(DomainMatcher.matches("family.cloudflare-dns.com", blocked)).isTrue()
        assertThat(DomainMatcher.matches("one.one.one.one", blocked)).isTrue()
        assertThat(DomainMatcher.matches("dns.quad9.net", blocked)).isTrue()
        assertThat(DomainMatcher.matches("dns10.quad9.net", blocked)).isTrue()
        assertThat(DomainMatcher.matches("dns11.quad9.net", blocked)).isTrue()
        assertThat(DomainMatcher.matches("doh.opendns.com", blocked)).isTrue()
        assertThat(DomainMatcher.matches("doh.familyshield.opendns.com", blocked)).isTrue()
        assertThat(DomainMatcher.matches("doh.sandbox.opendns.com", blocked)).isTrue()
        assertThat(DomainMatcher.matches("dns.adguard-dns.com", blocked)).isTrue()
        assertThat(DomainMatcher.matches("family.adguard-dns.com", blocked)).isTrue()
        assertThat(DomainMatcher.matches("unfiltered.adguard-dns.com", blocked)).isTrue()
        assertThat(DomainMatcher.matches("doh.cleanbrowsing.org", blocked)).isTrue()
        assertThat(DomainMatcher.matches("family-filter-dns.cleanbrowsing.org", blocked)).isTrue()
        assertThat(DomainMatcher.matches("freedns.controld.com", blocked)).isTrue()
        assertThat(DomainMatcher.matches("p0.freedns.controld.com", blocked)).isTrue()
        assertThat(DomainMatcher.matches("dns.controld.com", blocked)).isTrue()
        assertThat(DomainMatcher.matches("abc123.dns.nextdns.io", blocked)).isTrue()
        assertThat(DomainMatcher.matches("dns.alidns.com", blocked)).isTrue()
        assertThat(DomainMatcher.matches("doh.pub", blocked)).isTrue()
        assertThat(DomainMatcher.matches("dot.pub", blocked)).isTrue()
        assertThat(DomainMatcher.matches("dns.pub", blocked)).isTrue()
        assertThat(DomainMatcher.matches("doh.360.cn", blocked)).isTrue()
        assertThat(DomainMatcher.matches("dot.360.cn", blocked)).isTrue()
    }

    @Test
    fun `does not block the providers' ordinary websites`() {
        val blocked = EncryptedDnsBlocklist.DOMAINS

        assertThat(DomainMatcher.matches("google.com", blocked)).isFalse()
        assertThat(DomainMatcher.matches("cloudflare.com", blocked)).isFalse()
        assertThat(DomainMatcher.matches("quad9.net", blocked)).isFalse()
        assertThat(DomainMatcher.matches("opendns.com", blocked)).isFalse()
        assertThat(DomainMatcher.matches("adguard-dns.com", blocked)).isFalse()
        assertThat(DomainMatcher.matches("nextdns.io", blocked)).isFalse()
        assertThat(DomainMatcher.matches("alidns.com", blocked)).isFalse()
        assertThat(DomainMatcher.matches("360.cn", blocked)).isFalse()
        assertThat(DomainMatcher.matches("dnspod.cn", blocked)).isFalse()
        assertThat(DomainMatcher.matches("cleanbrowsing.org", blocked)).isFalse()
    }

    @Test
    fun `entries are normalized`() {
        EncryptedDnsBlocklist.DOMAINS.forEach { domain ->
            assertThat(domain).isEqualTo(domain.lowercase().trimEnd('.'))
        }
    }
}
