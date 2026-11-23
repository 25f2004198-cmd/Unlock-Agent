package com.unlockagent

/** Sends the conversation to Claude or Gemini, depending on which kind of key is saved. */
object Agent {
    enum class Provider(val label: String) { CLAUDE("Claude"), GEMINI("Gemini") }

    /** Anthropic keys start with "sk-ant-"; anything else is treated as a Gemini key. */
    fun provider(apiKey: String): Provider =
        if (apiKey.startsWith("sk-ant-")) Provider.CLAUDE else Provider.GEMINI

    fun send(apiKey: String, system: String, messages: List<ChatMessage>): AgentReply =
        when (provider(apiKey)) {
            Provider.CLAUDE -> ClaudeClient.send(apiKey, system, messages)
            Provider.GEMINI -> GeminiClient.send(apiKey, system, messages)
        }
}
