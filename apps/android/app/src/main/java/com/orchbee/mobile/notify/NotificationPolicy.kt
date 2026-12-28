package com.orchbee.mobile.notify

import com.orchbee.mobile.protocol.*

data class Notice(val tag: String, val target: String? = null, val title: String = "", val silent: Boolean = true)

class NotificationPolicy {
    private data class Transition(val status: Status, val key: Uint64Dec?) {
        val urgent get() = status == Status.blocked || status == Status.error
    }
    private var session: String? = null
    private var previous = emptyMap<String, Transition>()
    private val seen = mutableMapOf<Pair<String, Status>, Uint64Dec>()
    private val lastAlert = mutableMapOf<String, Long>()
    private val posted = mutableSetOf<String>()
    private var summary = emptyMap<String, Transition>()
    private val completed = mutableListOf<String>()
    var due: Long? = null
        private set

    fun clear(): List<Notice> {
        session = null
        previous = emptyMap()
        seen.clear()
        lastAlert.clear()
        summary = emptyMap()
        discardDone()
        return posted.map { Notice(it) }.also { posted.clear() }
    }

    fun discardDone() {
        completed.clear()
        due = null
    }

    fun flush(now: Long): Notice? {
        if (now < (due ?: return null)) return null
        posted.add("done")
        return Notice("done", completed.last(), "已完成 · ${completed.size} 项").also { discardDone() }
    }

    fun update(id: String, agents: List<AgentV1>, now: Long, hour: Int, reconnect: Boolean = false,
               urgentOnly: Boolean = false, quietStart: Int = 0, quietEnd: Int = 0, foreground: Boolean = false): List<Notice> = buildList {
        val current = agents.associate { it.terminalId to Transition(it.status, it.sequence) }
        val initial = session != id
        if (initial) {
            addAll(this@NotificationPolicy.clear())
            session = id
        }
        val quiet = if (quietStart <= quietEnd) hour in quietStart until quietEnd
            else hour >= quietStart || hour < quietEnd
        if (urgentOnly || reconnect || foreground) discardDone()
        flush(now)?.let { add(it) }
        lastAlert.entries.removeAll { now - it.value >= 60_000 }
        for (target in previous.keys) {
            val tag = "agent:$target"
            if ((foreground || reconnect || current[target]?.urgent != true) && posted.remove(tag)) add(Notice(tag))
        }
        val pending = if (foreground || initial) emptyMap() else if (reconnect) current.filterValues { it.urgent }
            else summary.filter { (target, state) -> current[target] == state }
        if (pending != summary) {
            summary = pending
            if (pending.isEmpty()) {
                posted.remove("pending")
                add(Notice("pending"))
            } else {
                posted.add("pending")
                add(Notice("pending", pending.keys.first(), "仍待处理 · ${pending.size} 项"))
            }
        }
        for ((target, state) in current) {
            if (!state.urgent && state.status != Status.done) continue
            val key = target to state.status
            if (state.key != null) {
                if (seen[key]?.let { it >= state.key } == true) continue
                seen[key] = state.key
            }
            if (initial || reconnect || foreground || previous[target] == state) continue
            if (state.urgent) {
                val silent = quiet || target in lastAlert
                if (!silent) lastAlert[target] = now
                val tag = "agent:$target"
                posted.add(tag)
                add(Notice(tag, target, if (state.status == Status.blocked) "等待人工处理" else "Agent 出错", silent))
            } else if (state.status == Status.done && !urgentOnly) {
                if (due == null) due = now + 30_000
                completed.add(target)
            }
        }
        previous = current
    }
}
