package com.orchbee.mobile

import com.orchbee.mobile.notify.*
import com.orchbee.mobile.protocol.*
import org.junit.Assert.*
import org.junit.Test

class NotificationPolicyTest {
    private val p = NotificationPolicy()
    private val a = AgentV1("a", "p", "panel", null, "test", Status.blocked, Uint64Dec("1"))
    private val b = a.copy(terminalId = "b", status = Status.error)
    private val done = a.copy(status = Status.done)
    @Test fun baselineReplayAndSessionChange() {
        assertTrue(p.update("s", listOf(a, b), 0, 12, true).isEmpty())
        assertTrue(p.update("s", listOf(a.copy(name = "x"), b), 1, 12).isEmpty())
        val next = a.copy(sequence = Uint64Dec("2"))
        assertFalse(p.update("s", listOf(next, b), 2, 12).single().silent)
        assertTrue(p.update("s", listOf(next, b), 90000, 12).isEmpty())
        assertNull(p.update("new", listOf(next), 90001, 12).single().target)
    }
    @Test fun cooldownAndWithdrawal() {
        for (exit in listOf(Status.working, Status.done, Status.idle, null)) {
            p.clear()
            p.update("s", emptyList(), 0, 12)
            assertTrue(p.update("s", listOf(a, b), 1, 12).count { !it.silent } == 2)
            val error = a.copy(status = Status.error)
            assertTrue(p.update("s", listOf(error, b), 60000, 12).single().silent)
            assertFalse(p.update("s", listOf(a.copy(sequence = Uint64Dec("3")), b), 60001, 12).single().silent)
            assertEquals(Notice("agent:a"), p.update("s", listOfNotNull(b, exit?.let { a.copy(status = it) }), 60002, 12).single())
        }
    }
    @Test fun reconnectOnlyPending() {
        p.update("s", emptyList(), 0, 12)
        val notices = p.update("s", listOf(a, b, done.copy(terminalId = "c")), 1, 12, true)
        assertEquals(Notice("pending", "a", "仍待处理 · 2 项"), notices.single())
        assertNull(p.due)
        assertEquals("b", p.update("s", listOf(b), 2, 12).single().target)
        assertEquals(Notice("pending"), p.update("s", emptyList(), 3, 12).single())
    }
    @Test fun replayAfterDisappearanceAndForeground() {
        p.update("s", listOf(a), 0, 12)
        p.update("s", emptyList(), 1, 12)
        assertTrue(p.update("s", listOf(a), 2, 12).isEmpty())
        assertTrue(p.update("s", listOf(b, done), 3, 12, foreground = true).isEmpty())
        assertNull(p.due)
        assertFalse(p.update("s", listOf(b.copy(sequence = Uint64Dec("2"))), 4, 12).single().silent)
    }
    @Test fun fixedWindow() {
        p.update("s", emptyList(), 0, 12)
        p.update("s", listOf(done), 1, 12)
        p.update("s", listOf(done, done.copy(terminalId = "b")), 30000, 12)
        assertNull(p.flush(30000))
        assertEquals(Notice("done", "b", "已完成 · 2 项"), p.flush(30001))
        assertNull(p.flush(60001))
    }
    @Test fun preferences() {
        for (hour in listOf(22, 0, 7, 8, 21)) {
            p.clear()
            p.update("s", emptyList(), 0, hour)
            assertEquals(hour !in 8..21, p.update("s", listOf(b, done), 1, hour, false, true, 22, 8).single().silent)
            assertNull(p.due)
        }
    }
}
