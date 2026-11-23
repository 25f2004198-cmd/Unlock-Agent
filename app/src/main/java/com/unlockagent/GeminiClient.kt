package com.unlockagent

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

/** Minimal Gemini API client (generateContent). Blocking: call it off the main thread. */
object GeminiClient {
    private const val BASE = "https://generativelanguage.googleapis.com/v1beta/models/"

    private class Attempt(val model: String, val timeoutMs: Int)

    /**
     * Tried in order. In testing the "lite" models answered in about 1 second, while the
     * full Flash models took 15-60 seconds or returned "high demand" (503) on the free tier.
     * A model that is overloaded (503), rate limited (429), retired (404) or too slow is
     * skipped for the next one.
     */
    private val ATTEMPTS = listOf(
        Attempt("gemini-flash-lite-latest", 10_000),
        Attempt("gemini-3.1-flash-lite", 10_000),
        Attempt("gemini-3.5-flash", 20_000),
    )

    /** Give up (and fail open after an unlock) once this much time has passed. */
    private const val TOTAL_BUDGET_MS = 30_000L

    // Some Gemini models think before answering and that counts toward this limit (~450 tokens
    // in testing), so it's higher than the Claude limit to leave room for the reply and its tag.
    private const val MAX_OUTPUT_TOKENS = 1024

    private class TryNextModel(message: String) : Exception(message)

    /**
     * Streams the reply: [onText] gets the whole text so far after every piece (if a model fails
     * mid-reply and the next one is tried, the text simply starts again).
     * [onRateLimited] is called for each model that answers 429 (free-tier limit reached).
     */
    fun send(
        apiKey: String,
        system: String,
        messages: List<ChatMessage>,
        onRateLimited: () -> Unit = {},
        onText: (String) -> Unit = {},
    ): AgentReply {
        val deadline = System.currentTimeMillis() + TOTAL_BUDGET_MS
        var lastError = "no model available"
        for (attempt in ATTEMPTS) {
            val remaining = (deadline - System.currentTimeMillis()).toInt()
            if (remaining < 3_000) break
            try {
                return call(attempt.model, minOf(attempt.timeoutMs, remaining), apiKey, system, messages, onText)
            } catch (e: TryNextModel) {
                lastError = e.message ?: lastError
                if (lastError.contains("HTTP 429")) onRateLimited()
            } catch (e: SocketTimeoutException) {
                lastError = "${attempt.model}: too slow"
            }
        }
        if (lastError.contains("HTTP 429")) throw ApiException("Gemini's free daily limit is used up ($lastError)")
        throw ApiException("Gemini is busy right now ($lastError)")
    }

    private fun call(
        model: String,
        timeoutMs: Int,
        apiKey: String,
        system: String,
        messages: List<ChatMessage>,
        onText: (String) -> Unit,
    ): AgentReply {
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

        val conn = URL("$BASE$model:streamGenerateContent?alt=sse").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = minOf(10_000, timeoutMs)
            conn.readTimeout = timeoutMs // max wait between pieces
            conn.doOutput = true
            conn.setRequestProperty("x-goog-api-key", apiKey)
            conn.setRequestProperty("content-type", "application/json")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                if (code == 404 || code == 429 || code >= 500) throw TryNextModel("$model: HTTP $code")
                throw ApiException("HTTP $code: ${errorMessage(err)}")
            }

            // Server-sent events: one "data: {json}" line per piece of the reply.
            val reply = StringBuilder()
            var modelVersion = model
            var finishReason = ""
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (!line.startsWith("data:")) continue
                    val json = JSONObject(line.removePrefix("data:").trim())
                    json.optJSONObject("promptFeedback")?.optString("blockReason")?.takeIf { it.isNotEmpty() }?.let {
                        throw ApiException("request was blocked ($it)")
                    }
                    // modelVersion names the real model behind an alias like gemini-flash-lite-latest.
                    json.optString("modelVersion").takeIf { it.isNotEmpty() }?.let { modelVersion = it }
                    val candidate = json.optJSONArray("candidates")?.optJSONObject(0) ?: continue
                    candidate.optString("finishReason").takeIf { it.isNotEmpty() }?.let { finishReason = it }
                    val parts = candidate.optJSONObject("content")?.optJSONArray("parts") ?: continue
                    var added = false
                    for (i in 0 until parts.length()) {
                        val part = parts.getJSONObject(i)
                        if (part.optBoolean("thought", false)) continue
                        val t = part.optString("text")
                        if (t.isNotEmpty()) {
                            reply.append(t)
                            added = true
                        }
                    }
                    if (added) onText(reply.toString())
                }
            }
            if (reply.isBlank()) throw ApiException("empty reply ($finishReason)")
            return AgentReply(reply.toString(), modelVersion)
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
