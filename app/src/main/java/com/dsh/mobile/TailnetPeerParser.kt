package com.dsh.mobile

import org.json.JSONObject
import java.util.Locale

/**
 * Converts a Tailscale LocalAPI status snapshot into safe HTTPS peer candidates.
 *
 * This parser deliberately does not perform network discovery itself. The
 * Tailscale engine adapter supplies its status JSON once the optional tunnel
 * flavor is integrated. Only online peers with a valid MagicDNS *.ts.net name
 * are eligible for HTTPS; tailnet IPs are never substituted for TLS identity.
 */
data class TailnetPeer(
    val peerId: String,
    val displayName: String,
    val dnsName: String,
    val endpoint: String
)

object TailnetPeerParser {
    private const val MAX_PEERS = 256
    private const val MAGIC_DNS_SUFFIX = ".ts.net"

    /**
     * Parses the "Peer" object returned by Tailscale LocalAPI GET /status.
     * Invalid snapshots and malformed peer entries are ignored safely.
     */
    fun parseStatus(statusJson: String): List<TailnetPeer> {
        if (statusJson.isBlank() || statusJson.length > 1_000_000) return emptyList()
        return try {
            val status = JSONObject(statusJson)
            val peers = status.optJSONObject("Peer") ?: return emptyList()
            val ids = peers.keys()
            val result = LinkedHashMap<String, TailnetPeer>()
            while (ids.hasNext() && result.size < MAX_PEERS) {
                val id = ids.next()
                val peer = peers.optJSONObject(id) ?: continue
                // Missing Online is not treated as online: stale/partial
                // snapshots must never trigger connection attempts.
                if (!peer.has("Online") || !peer.optBoolean("Online", false)) continue
                val dns = normalizeMagicDns(peer.optString("DNSName", "")) ?: continue
                val hostName = peer.optString("HostName", "")
                    .trim()
                    .takeIf { it.isNotBlank() && it.length <= 128 }
                val displayName = hostName ?: dns.removeSuffix(MAGIC_DNS_SUFFIX)
                result[dns] = TailnetPeer(
                    peerId = id.take(256),
                    displayName = displayName,
                    dnsName = dns,
                    endpoint = "https://$dns/"
                )
            }
            result.values.toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Accept only DNS names in the tailnet's MagicDNS namespace. This prevents
     * status data from turning peer discovery into arbitrary URL navigation.
     */
    internal fun normalizeMagicDns(raw: String): String? {
        var value = raw.trim().lowercase(Locale.ROOT)
        if (value.endsWith(".")) value = value.dropLast(1)
        if (value.length !in 8..253 || !value.endsWith(MAGIC_DNS_SUFFIX)) return null
        if (value.contains("://") || value.contains('/') || value.contains('@') ||
            value.contains(':') || value.contains('?') || value.contains('#') ||
            value.any { it.isWhitespace() }) return null

        val labels = value.split('.')
        if (labels.size < 3 || labels.any { label ->
                label.isEmpty() || label.length > 63 ||
                    !isAsciiAlphaNumeric(label.first()) ||
                    !isAsciiAlphaNumeric(label.last()) ||
                    label.any { !(isAsciiAlphaNumeric(it) || it == '-') }
            }) return null
        return value
    }

    private fun isAsciiAlphaNumeric(char: Char): Boolean =
        char in 'a'..'z' || char in '0'..'9'
}
