package com.orchbee.mobile.state

import com.orchbee.mobile.protocol.*

data class Approval(val label: String, val keys: List<Key>)

object ApprovalParser {
    // v1 has no literal y/n keys. Accept only a selected, single-use option and explicit cancel binding.
    private val codex = Regex("""Would you like to run the following command\?\n+ *\$ [^\n]+\n+ *[›❯] 1\. Yes, proceed \(y\)\n +2\. No, and tell Codex what to do differently \(esc\)(?:\n+ *Press enter to confirm or esc to cancel)?""")
    fun actions(agent: AgentV1, context: ReadAgent): List<Approval> {
        if (agent.status != Status.blocked || agent.sequence == null || context.truncated ||
            !agent.provider.equals("codex", true)) return emptyList()
        val text = context.text.replace("\r\n", "\n").trim()
        if (text.any { it.isISOControl() && it != '\n' } || !codex.matches(text)) return emptyList()
        return listOf(Approval("允许本次", listOf(Key.enter)), Approval("拒绝", listOf(Key.esc)))
    }

    fun request(original: AgentV1, context: ReadAgent, current: AgentV1, latest: ReadAgent, action: Approval): SendKeysRequest? {
        val sequence = original.sequence ?: return null
        if (!validate(original, context, current, latest, action)) return null
        return SendKeysRequest(action.keys, original.status, sequence)
    }

    fun validate(original: AgentV1, context: ReadAgent, current: AgentV1, latest: ReadAgent, action: Approval) =
        original == current && context == latest && action in actions(current, latest)
}
