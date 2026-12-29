package com.orchbee.mobile.state

import androidx.compose.runtime.*
import com.orchbee.mobile.net.HttpFailure
import com.orchbee.mobile.protocol.*
import kotlinx.coroutines.*

data class InlineApprovalState(
    val agent: AgentV1, val context: ReadAgent? = null, val error: String? = null
) {
    val loading get() = context == null && error == null
    val actions = context?.let { ApprovalParser.actions(agent, it) }.orEmpty()
}

internal class InlineApprovalController(
    private val scope: CoroutineScope, private val unauthorized: () -> Unit,
    private val read: suspend (String) -> ReadAgent
) {
    var state by mutableStateOf<InlineApprovalState?>(null)
        private set
    private var job: Job? = null

    fun sync(agent: AgentV1?) {
        val target = agent?.takeIf { it.status == Status.blocked }
        val old = state
        if (old?.agent?.terminalId == target?.terminalId && old?.agent?.sequence == target?.sequence) {
            if (old != null && target != null && old.agent != target) state = old.copy(agent = target)
            return
        }
        job?.cancel()
        state = target?.let { InlineApprovalState(it) }
        if (target == null) return
        job = scope.launch {
            delay(180)
            try {
                val context = read(target.terminalId)
                ensureActive()
                state = state?.copy(context = context)
            } catch (e: Exception) {
                ensureActive()
                if (e is HttpFailure && e.status == 401) unauthorized()
                else state = state?.copy(error = "无法读取问题，请在终端核实")
            }
        }
    }
}
