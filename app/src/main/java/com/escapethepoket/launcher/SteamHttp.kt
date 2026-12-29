package com.escapethepoket.launcher

import `in`.dragonbra.javasteam.steam.steamclient.configuration.SteamConfiguration
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * DNS-over-HTTPS resolver for OkHttp.
 *
 * Some mobile carrier DNS resolvers fail to resolve certain SteamPipe CDN
 * hostnames (observed on-device as `UnknownHostException` /
 * `EAI_NODATA` for hosts such as `alibaba.cdn.steampipe.steamcontent.com`
 * and `cache7-tyo3.steamcontent.com`, even though both resolve fine in
 * public DNS). Routing lookups through public DoH providers bypasses the
 * carrier resolver. If DoH is unreachable we fall back to the platform
 * resolver, and finally let [UnknownHostException] propagate so the
 * caller's existing bad-host blacklisting can take over.
 */
internal class DohDns : Dns {

    private data class CacheEntry(
        val addresses: List<InetAddress>,
        val expiresAtMs: Long
    )

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    override fun lookup(hostname: String): List<InetAddress> {
        val now = System.currentTimeMillis()
        cache[hostname]?.let { entry ->
            if (entry.expiresAtMs > now) return entry.addresses
        }
        val resolved = resolveViaDoh(hostname)
        if (!resolved.isNullOrEmpty()) {
            cache[hostname] = CacheEntry(resolved, now + CACHE_TTL_MS)
            return resolved
        }
        // Last resort: platform resolver (throws UnknownHostException on failure).
        return Dns.SYSTEM.lookup(hostname)
    }

    private fun resolveViaDoh(hostname: String): List<InetAddress>? {
        for (baseUrl in PROVIDERS) {
            try {
                val addresses = mutableListOf<InetAddress>()
                // IPv6 first: OkHttp prefers IPv6 addresses when available.
                addresses += query(baseUrl, hostname, TYPE_AAAA)
                addresses += query(baseUrl, hostname, TYPE_A)
                if (addresses.isNotEmpty()) return addresses
            } catch (e: Exception) {
                // Provider unreachable/blocked: try the next one.
            }
        }
        return null
    }

    private fun query(baseUrl: String, hostname: String, type: Int): List<InetAddress> {
        val encoded = URLEncoder.encode(hostname, "UTF-8")
        val conn = (URL("$baseUrl?name=$encoded&type=$type").openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 5_000
            requestMethod = "GET"
            setRequestProperty("Accept", "application/dns-json")
        }
        try {
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return emptyList()
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val answer = JSONObject(body).optJSONArray("Answer") ?: return emptyList()
            val out = mutableListOf<InetAddress>()
            for (i in 0 until answer.length()) {
                val item = answer.getJSONObject(i)
                if (item.optInt("type") == type) {
                    val data = item.optString("data")
                    if (data.isNotBlank()) {
                        // IP literal: InetAddress.getByName parses it without DNS.
                        out += InetAddress.getByName(data)
                    }
                }
            }
            return out
        } finally {
            conn.disconnect()
        }
    }

    private companion object {
        const val TYPE_A = 1
        const val TYPE_AAAA = 28
        const val CACHE_TTL_MS = 240_000L
        val PROVIDERS = listOf(
            "https://dns.google/resolve",
            "https://cloudflare-dns.com/dns-query"
        )
    }
}

/**
 * Builds the JavaSteam [SteamConfiguration] used by the depot downloader.
 * The CDN client reads `configuration.httpClient`, so injecting an
 * OkHttpClient with [DohDns] makes manifest/chunk downloads resolve
 * hostnames over DoH instead of the (sometimes broken) carrier DNS.
 */
internal object SteamHttp {

    private val dns = DohDns()

    fun newConfiguration(): SteamConfiguration {
        val httpClient = OkHttpClient.Builder()
            .dns(dns)
            .build()
        return SteamConfiguration.create { builder ->
            builder.withHttpClient(httpClient)
            Unit
        }
    }
}
