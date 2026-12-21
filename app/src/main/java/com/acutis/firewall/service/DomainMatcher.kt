package com.acutis.firewall.service

/**
 * Matches a queried domain against the combined blocked-domain set.
 *
 * A listed domain blocks itself and its subdomains. A `*.<domain>` entry blocks
 * subdomains of that domain as well. Matching is case-insensitive and tolerates
 * a trailing dot in the query.
 */
internal object DomainMatcher {

    fun matches(domain: String, blockedDomains: Set<String>): Boolean {
        val normalized = domain.lowercase().trimEnd('.')

        // Direct match
        if (blockedDomains.contains(normalized)) {
            return true
        }

        // Check parent domains and wildcards
        val parts = normalized.split(".")
        for (i in parts.indices) {
            val parent = parts.subList(i, parts.size).joinToString(".")
            if (blockedDomains.contains(parent)) {
                return true
            }
            if (blockedDomains.contains("*.$parent")) {
                return true
            }
        }

        return false
    }
}
