package com.unlockagent

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Minimal Gemini API client (generateContent). Blocking: call it off the main thread. */
object GeminiClient {
    private const val BASE = "https://generativelanguage.googleapis.com/v1beta/models/"

    /**
     * Tried in order. Free-tier models are often briefly overloaded (503) or rate limited (429),
     * and old ones get retired (404), so the next model is tried when that happens.
     */
    private val MODELS = listOf("gemini-flash-latest", "gemini-3.5-flash", "gemini-flash-lite-latest")

    // Gemini thinks before answering and that counts toward this limit (~400 tokens in testing),
    // so it's higher than the Claude limit to leave room for the reply and its decision tag.
    private const val MAX_OUTPUT_TOKENS = 1024

    private class TryNextModel(message: String) : Exception(message)

    fun send(apiKey: String, system: String, messages: List<ChatMessage>): String {
        var lastError = "no model available"
        for (model in MODELS) {
            try {
                return call(model, apiKey, system, messages)
            } catch (e: TryNextModel) {
                lastError = e.message ?: lastError
            }
        }
        throw ApiException("Gemini is busy right now ($lastError)")
    }

    private fun call(model: String, apiKey: String, system: String, messages: List<ChatMessage>): String {
        val contents = JSONArray()
        messages.forEach { m ->
            contents.put(
                JSONObject()
                    .put("role", if (m.role == "assistant") "model" else "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", m.content)))
            )
        }
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", contents)
            .put("generationConfig", JSONObject().put("maxOutputTokens", MAX_OUTPUT_TOKENS))

        val conn = URL("$BASE$model:generateContent").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.doOutput = true
            conn.setRequestProperty("x-goog-api-key", apiKey)
            conn.setRequestProperty("content-type", "application/json")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val ok = code in 200..299
            val text = (if (ok) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code == 404 || code == 429 || code >= 500) throw TryNextModel("$model: HTTP $code")
            if (!ok) throw ApiException("HTTP $code: ${errorMessage(text)}")

            val json = JSONObject(text)
            json.optJSONObject("promptFeedback")?.optString("blockReason")?.takeIf { it.isNotEmpty() }?.let {
                throw ApiException("request was blocked ($it)")
            }
            val candidate = json.optJSONArray("candidates")?.optJSONObject(0)
                ?: throw ApiException("empty response")
            val parts = candidate.optJSONObject("content")?.optJSONArray("parts") ?: JSONArray()
            val reply = StringBuilder()
            for (i in 0 until parts.length()) {
                val part = parts.getJSONObject(i)
                if (!part.optBoolean("thought", false)) reply.append(part.optString("text"))
            }
            if (reply.isBlank()) throw ApiException("empty reply (${candidate.optString("finishReason")})")
            return reply.toString()
        } finally {
            conn.disconnect()
        }
    }

    private fun errorMessage(body: String): String =
        try {
            JSONObject(body).getJSONObject("error").optString("message", body).take(200)
        } catch (e: Exception) {
            body.take(200)
        }
}
