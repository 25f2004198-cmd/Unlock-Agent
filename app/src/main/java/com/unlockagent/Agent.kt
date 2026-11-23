package com.unlockagent

import android.content.Context

/** Sends the conversation to Claude or Gemini, depending on which kind of key is saved. */
object Agent {
    enum class Provider(val label: String) { CLAUDE("Claude"), GEMINI("Gemini") }

    /** Anthropic keys start with "sk-ant-"; anything else is treated as a Gemini key. */
    fun provider(apiKey: String): Provider =
        if (apiKey.startsWith("sk-ant-")) Provider.CLAUDE else Provider.GEMINI

    /**
     * Sends the conversation, streaming the reply to [onText] (called off the main thread with
     * the text so far), and records today's API usage (Settings → Diagnostics).
     */
    fun send(
        context: Context,
        apiKey: String,
        system: String,
        messages: List<ChatMessage>,
        onText: (String) -> Unit = {},
    ): AgentReply {
        try {
            val reply = when (provider(apiKey)) {
                Provider.CLAUDE -> ClaudeClient.send(apiKey, system, messages, onText)
                Provider.GEMINI -> GeminiClient.send(apiKey, system, messages, { Diagnostics.recordRateLimited(context) }, onText)
            }
            Diagnostics.recordRequest(context, ok = true, model = reply.model, error = null)
            return reply
        } catch (e: Exception) {
            // Gemini reports each 429 as it falls back; Claude has no fallback, so count it here.
            if (provider(apiKey) == Provider.CLAUDE && e.message?.contains("HTTP 429") == true) {
                Diagnostics.recordRateLimited(context)
            }
            Diagnostics.recordRequest(context, ok = false, model = null, error = e.message ?: e.javaClass.simpleName)
            throw e
        }
    }
}
