package com.acutis.firewall.blocklist

import android.content.Context
import android.content.Intent
import android.util.Log
import com.acutis.firewall.data.db.BlockedSiteDao
import com.acutis.firewall.data.db.entities.BlockCategory
import com.acutis.firewall.data.db.entities.BlockedSite
import com.acutis.firewall.service.FirewallVpnService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BlocklistDownloader @Inject constructor(
    @ApplicationContext private val context: Context,
    private val blockedSiteDao: BlockedSiteDao,
    private val fetcher: HttpFetcher
) {
    companion object {
        private const val TAG = "BlocklistDownloader"

        // Adult content blocklists
        val ADULT_LISTS = listOf(
            "https://raw.githubusercontent.com/StevenBlack/hosts/master/alternates/porn-only/hosts",
            "https://raw.githubusercontent.com/4skinSkywalker/Anti-Porn-HOSTS-File/master/HOSTS.txt"
        )

        // Malware/phishing blocklists. URLhaus retired its public hostfile download
        // (urlhaus.abuse.ch/downloads/hostfile/ now answers 410 Gone); this mirror is
        // regenerated from the same feed. NetAPI publishes phishing and malware domains
        // that are confirmed now, one per line (a domain leaves 48 hours after its last
        // confirmation), CC BY 4.0: https://netapi.com/compromised-urls/
        val MALWARE_LISTS = listOf(
            "https://malware-filter.gitlab.io/malware-filter/urlhaus-filter-hosts.txt",
            "https://raw.githubusercontent.com/StevenBlack/hosts/master/data/StevenBlack/hosts",
            "https://netapi.com/api2/netapi-compromised-domains-short.txt"
        )

        // Gambling blocklists
        val GAMBLING_LISTS = listOf(
            "https://raw.githubusercontent.com/StevenBlack/hosts/master/alternates/gambling-only/hosts"
        )

        // Social media blocklists
        val SOCIAL_MEDIA_LISTS = listOf(
            "https://raw.githubusercontent.com/StevenBlack/hosts/master/alternates/social-only/hosts"
        )
    }

    data class DownloadResult(
        val success: Boolean,
        val domainsAdded: Int,
        val urlsAttempted: Int = 0,
        val urlsSucceeded: Int = 0,
        val error: String? = null
    )

    suspend fun downloadAndSaveBlocklist(
        category: BlockCategory,
        urls: List<String> = getUrlsForCategory(category)
    ): DownloadResult = withContext(Dispatchers.IO) {
        val totalAdded: Int
        val allDomains = mutableSetOf<String>()
        var urlsSucceeded = 0
        val failures = mutableListOf<String>()

        for (url in urls) {
            try {
                Log.d(TAG, "Downloading from: $url")
                val domains = downloadHostsFile(url)
                Log.d(TAG, "Got ${domains.size} domains from $url")
                allDomains.addAll(domains)
                urlsSucceeded++
            } catch (e: Exception) {
                Log.e(TAG, "Error downloading $url", e)
                failures.add("${e.javaClass.simpleName}: ${e.message ?: "unknown"}")
            }
        }

        // If every source failed, don't wipe what we already have — report failure.
        if (urlsSucceeded == 0 && urls.isNotEmpty()) {
            return@withContext DownloadResult(
                success = false,
                domainsAdded = 0,
                urlsAttempted = urls.size,
                urlsSucceeded = 0,
                error = failures.firstOrNull() ?: "All ${urls.size} sources failed"
            )
        }

        try {
            val sites = allDomains.map { domain ->
                BlockedSite(
                    domain = domain,
                    category = category,
                    isEnabled = true,
                    isCustom = false
                )
            }

            blockedSiteDao.replaceCategory(category, sites)
            totalAdded = sites.size

            Log.d(TAG, "Saved $totalAdded domains for category $category")
            notifyBlocklistChanged()
            DownloadResult(
                success = true,
                domainsAdded = totalAdded,
                urlsAttempted = urls.size,
                urlsSucceeded = urlsSucceeded
            )

        } catch (e: Exception) {
            Log.e(TAG, "Error saving blocklist", e)
            DownloadResult(
                success = false,
                domainsAdded = 0,
                urlsAttempted = urls.size,
                urlsSucceeded = urlsSucceeded,
                error = e.message
            )
        }
    }

    private fun downloadHostsFile(urlString: String): Set<String> {
        val domains = mutableSetOf<String>()
        fetcher.fetchLines(urlString) { lines ->
            lines.forEach { line ->
                parseDomainFromLine(line)?.let { domain ->
                    domains.add(domain)
                }
            }
        }
        return domains
    }

    private fun parseDomainFromLine(line: String): String? {
        val trimmed = line.trim()

        // Skip comments and empty lines
        if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
            return null
        }

        // Handle hosts file format: "0.0.0.0 domain.com" or "127.0.0.1 domain.com"
        if (trimmed.startsWith("0.0.0.0") || trimmed.startsWith("127.0.0.1")) {
            val parts = trimmed.split(Regex("\\s+"))
            if (parts.size >= 2) {
                val domain = parts[1].lowercase().trim()
                if (isValidDomain(domain)) {
                    return domain
                }
            }
            return null
        }

        // Handle plain domain format
        val domain = trimmed.split(Regex("\\s+")).firstOrNull()?.lowercase()?.trim()
        if (domain != null && isValidDomain(domain)) {
            return domain
        }

        return null
    }

    private fun isValidDomain(domain: String): Boolean {
        if (domain.isEmpty()) return false
        if (domain == "localhost") return false
        if (domain == "local") return false
        if (domain.startsWith("0.0.0.0")) return false
        if (domain.startsWith("127.")) return false
        if (domain.startsWith("#")) return false
        if (!domain.contains(".")) return false
        // Basic domain validation
        return domain.matches(Regex("^[a-z0-9][a-z0-9.-]*[a-z0-9]$"))
    }

    private fun getUrlsForCategory(category: BlockCategory): List<String> {
        return when (category) {
            BlockCategory.ADULT -> ADULT_LISTS
            BlockCategory.MALWARE -> MALWARE_LISTS
            BlockCategory.GAMBLING -> GAMBLING_LISTS
            BlockCategory.SOCIAL_MEDIA -> SOCIAL_MEDIA_LISTS
            BlockCategory.CUSTOM -> emptyList()
        }
    }

    suspend fun downloadAllCategories(
        includeAdult: Boolean = true,
        includeMalware: Boolean = true,
        includeGambling: Boolean = false,
        includeSocialMedia: Boolean = false
    ): Map<BlockCategory, DownloadResult> {
        val results = mutableMapOf<BlockCategory, DownloadResult>()

        if (includeAdult) {
            results[BlockCategory.ADULT] = downloadAndSaveBlocklist(BlockCategory.ADULT)
        }
        if (includeMalware) {
            results[BlockCategory.MALWARE] = downloadAndSaveBlocklist(BlockCategory.MALWARE)
        }
        if (includeGambling) {
            results[BlockCategory.GAMBLING] = downloadAndSaveBlocklist(BlockCategory.GAMBLING)
        }
        if (includeSocialMedia) {
            results[BlockCategory.SOCIAL_MEDIA] = downloadAndSaveBlocklist(BlockCategory.SOCIAL_MEDIA)
        }

        notifyBlocklistChanged()
        return results
    }

    private fun notifyBlocklistChanged() {
        val intent = Intent(context, FirewallVpnService::class.java).apply {
            action = FirewallVpnService.ACTION_REFRESH_BLOCKLIST
        }
        try {
            context.startService(intent)
        } catch (e: Exception) {
            // Service might not be running, that's OK
        }
    }
}
