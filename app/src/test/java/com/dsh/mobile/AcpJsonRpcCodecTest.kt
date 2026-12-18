package com.dsh.mobile

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AcpJsonRpcCodecTest {
    @Test fun roundTripsRequestNotificationAndResponse() {
        val request = AcpJsonRpcCodec.decode(
            AcpJsonRpcCodec.request(7, "session/new", JSONObject().put("cwd", "/data"))
        ) as AcpInboundMessage.Request
        assertEquals(7, request.id)
        assertEquals("session/new", request.method)
        assertEquals("/data", request.params.getString("cwd"))

        val notification = AcpJsonRpcCodec.decode(
            AcpJsonRpcCodec.notification("session/cancel")
        ) as AcpInboundMessage.Notification
        assertEquals("session/cancel", notification.method)

        val response = AcpJsonRpcCodec.decode(
            AcpJsonRpcCodec.success(7, JSONObject().put("sessionId", "s1"))
        ) as AcpInboundMessage.Response
        assertEquals("s1", response.result?.getString("sessionId"))
        assertNull(response.error)
    }

    @Test fun parsesStructuredError() {
        val parsed = AcpJsonRpcCodec.decode(
            AcpJsonRpcCodec.failure("req-1", -32602, "Invalid params")
        ) as AcpInboundMessage.Response
        assertEquals("req-1", parsed.id)
        assertEquals(-32602, parsed.error?.code)
        assertEquals("Invalid params", parsed.error?.message)
    }

    @Test fun rejectsMalformedAndAmbiguousFrames() {
        listOf(
            """{"jsonrpc":"1.0","method":"x"}""",
            """{"jsonrpc":"2.0","method":"x","result":{}}""",
            """{"jsonrpc":"2.0","id":1}""",
            """{"jsonrpc":"2.0","method":""}""",
            """{"jsonrpc":"2.0","id":{},"result":{}}"""
        ).forEach { frame ->
            assertThrows(IllegalArgumentException::class.java) { AcpJsonRpcCodec.decode(frame) }
        }
    }

    @Test fun rejectsOversizedFramesAndInvalidMethodNames() {
        assertThrows(IllegalArgumentException::class.java) {
            AcpJsonRpcCodec.decode(" ".repeat(AcpJsonRpcCodec.MAX_LINE_CHARS + 1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AcpJsonRpcCodec.request(1, "bad\nmethod")
        }
    }
}
