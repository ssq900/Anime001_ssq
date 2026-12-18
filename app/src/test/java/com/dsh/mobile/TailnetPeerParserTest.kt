package com.dsh.mobile

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TailnetPeerParserTest {
    @Test
    fun onlyOnlinePeersWithValidMagicDnsNamesBecomeEndpoints() {
        val status = JSONObject().apply {
            put("Peer", JSONObject().apply {
                put("peer-a", JSONObject().apply {
                    put("Online", true)
                    put("DNSName", "workstation.example-tailnet.ts.net.")
                    put("HostName", "Workstation")
                    put("TailscaleIPs", org.json.JSONArray().put("100.64.0.10"))
                })
                put("peer-b", JSONObject().apply {
                    put("Online", false)
                    put("DNSName", "offline.example-tailnet.ts.net.")
                })
                put("peer-c", JSONObject().apply {
                    put("Online", true)
                    put("DNSName", "attacker.example.com")
                })
                put("peer-d", JSONObject().apply {
                    put("DNSName", "missing-online.example-tailnet.ts.net")
                })
                put("peer-e", JSONObject().apply {
                    put("Online", true)
                    put("DNSName", "https://evil.example-tailnet.ts.net/")
                })
            })
        }

        val peers = TailnetPeerParser.parseStatus(status.toString())

        assertEquals(1, peers.size)
        assertEquals("Workstation", peers.single().displayName)
        assertEquals("workstation.example-tailnet.ts.net", peers.single().dnsName)
        assertEquals("https://workstation.example-tailnet.ts.net/", peers.single().endpoint)
        assertEquals("peer-a", peers.single().peerId)
    }

    @Test
    fun normalizesCaseAndTrailingDotButRejectsNonAsciiLabels() {
        val status = JSONObject().apply {
            put("Peer", JSONObject().apply {
                put("one", JSONObject().apply {
                    put("Online", true)
                    put("DNSName", "Desk.Example-Tailnet.TS.NET.")
                })
                put("two", JSONObject().apply {
                    put("Online", true)
                    put("DNSName", "桌面.example-tailnet.ts.net")
                })
            })
        }

        val peers = TailnetPeerParser.parseStatus(status.toString())

        assertEquals(1, peers.size)
        assertEquals("desk.example-tailnet.ts.net", peers.single().dnsName)
    }

    @Test
    fun malformedOrOversizedStatusReturnsNoCandidates() {
        assertTrue(TailnetPeerParser.parseStatus("not-json").isEmpty())
        assertTrue(TailnetPeerParser.parseStatus("").isEmpty())
        assertTrue(TailnetPeerParser.parseStatus("x".repeat(1_000_001)).isEmpty())
        assertTrue(TailnetPeerParser.parseStatus(JSONObject().put("Self", JSONObject()).toString()).isEmpty())
    }
}
