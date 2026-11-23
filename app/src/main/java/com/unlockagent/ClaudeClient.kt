package com.unlockagent

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class ChatMessage(val role: String, val content: String)

/** A reply and the model that actually wrote it. */
data class AgentReply(val text: String, val model: String)

class ApiException(message: String) : IOException(message)

/** Minimal Claude Messages API client. Blocking: call it off the main thread. */
object ClaudeClient {
    private const val ENDPOINT = "https://api.anthropic.com/v1/messages"
    const val MODEL = "claude-haiku-5-5"
    private const val MAX_TOKENS = 300

    /**
     * Sends the whole conversation and streams the reply (tag included); [onText] gets the
     * whole text so far after every piece.
     */
    fun send(apiKey: String, system: String, messages: List<ChatMessage>, onText: (String) -> Unit = {}): AgentReply {
        val body = JSONObject()
            .put("model", MODEL)
            .put("max_tokens", MAX_TOKENS)
            .put("system", system)
            // Thinking would share the small 300-token cap with the reply and could cut off
            // the decision tag, so it's turned off for these short chat turns.
            .put("thinking", JSONObject().put("type", "disabled"))
            .put("stream", true)
            .put("messages", JSONArray().apply {
                messages.forEach { put(JSONObject().put("role", it.role).put("content", it.content)) }
            })

        val conn = URL(ENDPOINT).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 45_000
            conn.doOutput = true
            conn.setRequestProperty("x-api-key", apiKey)
            conn.setRequestProperty("anthropic-version", "2023-06-01")
            conn.setRequestProperty("content-type", "application/json")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                throw ApiException("HTTP $code: ${errorMessage(err)}")
            }

            // Server-sent events: "data: {json}" lines; text arrives in content_block_delta events.
            val reply = StringBuilder()
            var model = MODEL
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (!line.startsWith("data:")) continue
                    val json = JSONObject(line.removePrefix("data:").trim())
                    when (json.optString("type")) {
                        "message_start" -> json.optJSONObject("message")?.optString("model")?.takeIf { it.isNotEmpty() }?.let { model = it }
                        "content_block_delta" -> {
                            val delta = json.optJSONObject("delta")
                            if (delta?.optString("type") == "text_delta") {
                                reply.append(delta.optString("text"))
                                onText(reply.toString())
                            }
                        }
                        "message_delta" -> if (json.optJSONObject("delta")?.optString("stop_reason") == "refusal") {
                            throw ApiException("request was declined")
                        }
                        "error" -> throw ApiException(json.optJSONObject("error")?.optString("message") ?: "stream error")
                    }
                }
            }
            if (reply.isBlank()) throw ApiException("empty reply")
            return AgentReply(reply.toString(), model)
        } finally {
            conn.disconnect()
        }
    }

    private fun errorMessage(body: String): String =
        try {
            JSONObject(body).getJSONObject("error").optString("message", body)
        } catch (e: Exception) {
            body.take(200)
        }
}
