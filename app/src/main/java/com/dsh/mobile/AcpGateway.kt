package com.dsh.mobile

import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable

/**
 * Transport boundary for DSH's Agent Client Protocol.
 * Implementations may connect to a local process or an authenticated remote host;
 * the mobile UI and task orchestration must not depend on stdio process details.
 */
interface AcpGateway {
    fun createSession(absoluteWorkspace: String, timeout: Long = AcpStdioClient.DEFAULT_REQUEST_TIMEOUT_SECONDS): AcpStdioClient.Session
    fun resumeSession(sessionId: String, absoluteWorkspace: String, timeout: Long = AcpStdioClient.DEFAULT_REQUEST_TIMEOUT_SECONDS): AcpStdioClient.Session
    fun prompt(sessionId: String, text: String, timeout: Long = AcpStdioClient.DEFAULT_PROMPT_TIMEOUT_SECONDS): JSONObject
    fun cancel(sessionId: String)
    fun setConfigOption(sessionId: String, configId: String, value: String): JSONObject
    fun closeSession(sessionId: String): JSONObject
    fun addSessionUpdateListener(listener: (JSONObject) -> Unit): Closeable
}
