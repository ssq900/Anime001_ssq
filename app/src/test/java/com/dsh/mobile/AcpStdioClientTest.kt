package com.dsh.mobile

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AcpStdioClientTest {
    @Test
    fun performsInitializeCreatePromptUpdateAndCloseOverNdjson() {
        val temporary = Files.createTempDirectory("fake-dsh-acp").toFile()
        try {
            val script = File(temporary, "fake-acp")
            script.writeText(
                """#!/bin/sh
while IFS= read -r line; do
  case "${'$'}line" in
    *'"method":"initialize"'*)
      printf '%s\n' '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1}}'
      ;;
    *'"method":"session/new"'*)
      printf '%s\n' '{"jsonrpc":"2.0","id":2,"result":{"sessionId":"session-1","configOptions":[]}}'
      ;;
    *'"method":"session/prompt"'*)
      printf '%s\n' '{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"session-1","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"hello from DSH"}}}}'
      printf '%s\n' '{"jsonrpc":"2.0","id":3,"result":{"stopReason":"end_turn"}}'
      ;;
    *'"method":"session/close"'*)
      printf '%s\n' '{"jsonrpc":"2.0","id":4,"result":{}}'
      ;;
  esac
done
"""
            )
            script.setExecutable(true, true)
            val client = AcpStdioClient(ProcessBuilder(script.absolutePath).start())
            try {
                assertEquals(1, client.initialize().getInt("protocolVersion"))
                val session = client.createSession("/workspace")
                assertEquals("session-1", session.id)
                val received = StringBuilder()
                val subscription = client.addSessionUpdateListener { params ->
                    val update = params.optJSONObject("update")
                    received.append(update?.optJSONObject("content")?.optString("text").orEmpty())
                }
                val response = client.prompt(session.id, "Say hello")
                assertEquals("end_turn", response.getString("stopReason"))
                assertEquals("hello from DSH", received.toString())
                subscription.close()
                assertEquals(0, client.closeSession(session.id).length())
            } finally {
                client.close()
            }
        } finally {
            temporary.deleteRecursively()
        }
    }
}
}line" in
    *'"method":"initialize"'*)
      printf '%s\n' '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1}}'
      ;;
    *'"method":"session/new"'*)
      printf '%s\n' '{"jsonrpc":"2.0","id":2,"result":{"sessionId":"session-1","configOptions":[]}}'
      ;;
    *'"method":"session/prompt"'*)
      printf '%s\n' '{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"session-1","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"hello from DSH"}}}}'
      printf '%s\n' '{"jsonrpc":"2.0","id":3,"result":{"stopReason":"end_turn"}}'
      ;;
    *'"method":"session/close"'*)
      printf '%s\n' '{"jsonrpc":"2.0","id":4,"result":{}}'
      ;;
  esac
done
"""
            )
            script.setExecutable(true, true)
            val client = AcpStdioClient(ProcessBuilder(script.absolutePath).start())
            try {
                assertEquals(1, client.initialize().getInt("protocolVersion"))
                val session = client.createSession("/workspace")
                assertEquals("session-1", session.id)
                val received = StringBuilder()
                val subscription = client.addSessionUpdateListener { params ->
                    val update = params.optJSONObject("update")
                    received.append(update?.optJSONObject("content")?.optString("text").orEmpty())
                }
                val response = client.prompt(session.id, "Say hello")
                assertEquals("end_turn", response.getString("stopReason"))
                assertEquals("hello from DSH", received.toString())
                subscription.close()
                assertEquals(0, client.closeSession(session.id).length())
            } finally {
                client.close()
            }
        } finally {
            temporary.deleteRecursively()
        }
    }
}
