package com.dsh.mobile

import org.json.JSONObject

sealed class AcpInboundMessage {
    data class Request(val id: Any, val method: String, val params: JSONObject) : AcpInboundMessage()
    data class Notification(val method: String, val params: JSONObject) : AcpInboundMessage()
    data class Response(val id: Any, val result: JSONObject?, val error: RpcError?) : AcpInboundMessage()
}

data class RpcError(val code: Int, val message: String, val data: Any?)

/**
 * Strict JSON-RPC 2.0 line codec used by the future local ACP stdio transport.
 * It deliberately contains no process, session, tool or permission behavior.
 */
object AcpJsonRpcCodec {
    fun decode(line: String): AcpInboundMessage {
        require(line.isNotBlank() && line.length <= MAX_LINE_CHARS) { "Invalid JSON-RPC frame length" }
        val json = JSONObject(line)
        require(json.optString("jsonrpc") == "2.0") { "Unsupported JSON-RPC version" }
        val hasMethod = json.has("method")
        val hasResult = json.has("result")
        val hasError = json.has("error")
        require(!(hasMethod && (hasResult || hasError)) && !(hasResult && hasError)) {
            "Ambiguous JSON-RPC frame"
        }

        if (hasMethod) {
            val method = json.optString("method").trim()
            require(method.isNotEmpty() && method.length <= 256) { "Invalid JSON-RPC method" }
            val params = json.optJSONObject("params") ?: JSONObject()
            return if (json.has("id") && json.get("id") != JSONObject.NULL) {
                RequestId.validate(json.get("id"))
                AcpInboundMessage.Request(json.get("id"), method, params)
            } else {
                AcpInboundMessage.Notification(method, params)
            }
        }

        require(json.has("id") && json.get("id") != JSONObject.NULL) { "Response id is required" }
        val id = json.get("id")
        RequestId.validate(id)
        if (hasError) {
            val error = json.optJSONObject("error") ?: throw IllegalArgumentException("Invalid JSON-RPC error")
            val code = error.optInt("code", Int.MIN_VALUE)
            val message = error.optString("message").trim()
            require(code != Int.MIN_VALUE && message.isNotEmpty()) { "Invalid JSON-RPC error fields" }
            return AcpInboundMessage.Response(id, null, RpcError(code, message, error.opt("data")))
        }
        require(hasResult) { "JSON-RPC response must contain result or error" }
        val result = json.optJSONObject("result") ?: throw IllegalArgumentException("Expected object result")
        return AcpInboundMessage.Response(id, result, null)
    }

    fun request(id: Long, method: String, params: JSONObject = JSONObject()): String {
        require(id > 0)
        requireMethod(method)
        return JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("method", method)
            .put("params", params)
            .toString()
    }

    fun notification(method: String, params: JSONObject = JSONObject()): String {
        requireMethod(method)
        return JSONObject()
            .put("jsonrpc", "2.0")
            .put("method", method)
            .put("params", params)
            .toString()
    }

    fun success(id: Any, result: JSONObject = JSONObject()): String {
        RequestId.validate(id)
        return JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result).toString()
    }

    fun failure(id: Any, code: Int, message: String, data: Any? = null): String {
        RequestId.validate(id)
        require(message.isNotBlank())
        val error = JSONObject().put("code", code).put("message", message)
        if (data != null) error.put("data", data)
        return JSONObject().put("jsonrpc", "2.0").put("id", id).put("error", error).toString()
    }

    private fun requireMethod(method: String) {
        require(method.isNotBlank() && method.length <= 256 && !method.contains('\n'))
    }

    private object RequestId {
        fun validate(id: Any) {
            require(id is String || id is Number) { "JSON-RPC id must be a string or number" }
            if (id is String) require(id.isNotEmpty() && id.length <= 128) { "Invalid JSON-RPC id" }
            if (id is Number) require(id.toDouble().isFinite()) { "Invalid numeric JSON-RPC id" }
        }
    }

    const val MAX_LINE_CHARS = 1024 * 1024
}
