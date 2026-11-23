package com.unlockagent

/** The [[decision=... ]] tag the agent puts at the end of every message. */
data class AgentTag(
    val decision: String,
    val category: String?,
    val mood: String?,
    val target: String?,
    val budgetMinutes: Int?,
    val dopamine: Boolean,
    val remember: String?,
    /** What an allow window is for, e.g. "call mom". */
    val purpose: String?,
    /** The evening review in a line ("went well: ... / pulled me: ..."). */
    val review: String?,
    /** Length of an allow window (1-10, default 10). */
    val windowMinutes: Int,
    /** The message with the tag removed, as shown to the user. */
    val displayText: String,
)

object TagParser {
    val DECISIONS = setOf("talk", "allow", "not_now", "open")

    private val TAG = Regex("""\[\[(.*?)]]""", RegexOption.DOT_MATCHES_ALL)

    // key=value, key="quoted value" or key=“curly quoted value”
    private val FIELD = Regex("""(\w+)\s*=\s*(?:"([^"]*)"|“([^”]*)”|([^\s\]]+))""")

    /** Returns null when there is no tag or its decision isn't one of [DECISIONS]. */
    fun parse(raw: String): AgentTag? {
        val tag = TAG.findAll(raw).lastOrNull() ?: return null
        val fields = FIELD.findAll(tag.groupValues[1]).associate { m ->
            val value = m.groups[2]?.value ?: m.groups[3]?.value ?: m.groups[4]?.value ?: ""
            m.groupValues[1].lowercase() to value.trim()
        }
        val decision = fields["decision"]?.lowercase() ?: return null
        if (decision !in DECISIONS) return null

        return AgentTag(
            decision = decision,
            category = fields["category"]?.takeIf { it.isNotEmpty() },
            mood = fields["mood"]?.takeIf { it.isNotEmpty() },
            target = fields["target"]?.takeIf { it.isNotEmpty() },
            budgetMinutes = fields["budget"]?.let { Regex("""\d+""").find(it)?.value?.toIntOrNull() },
            dopamine = fields["dopamine"]?.lowercase() == "yes",
            remember = fields["remember"]?.takeIf { it.isNotEmpty() },
            purpose = fields["purpose"]?.takeIf { it.isNotEmpty() },
            review = fields["review"]?.takeIf { it.isNotEmpty() },
            windowMinutes = fields["minutes"]?.let { Regex("""\d+""").find(it)?.value?.toIntOrNull() }
                ?.coerceIn(1, AllowWindow.MAX_MINUTES) ?: AllowWindow.DEFAULT_MINUTES,
            displayText = TAG.replace(raw, "").trim(),
        )
    }
}
