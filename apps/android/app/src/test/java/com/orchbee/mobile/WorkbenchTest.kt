package com.orchbee.mobile

import com.orchbee.mobile.foldable.*
import com.orchbee.mobile.input.*
import com.orchbee.mobile.protocol.*
import com.orchbee.mobile.state.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.math.BigInteger

class FoldableLayoutTest {
    private val calc = FoldableLayoutCalculator
    @Test fun findN6OuterAndFreeform() {
        for ((width, height) in listOf(380 to 872, 480 to 680, 280 to 240)) {
            assertEquals(Layout(Posture.OUTER_SINGLE), calc.calculate(width, height, 0))
        }
    }

    @Test fun findN6FlatIsOneCanvas() {
        val flat = calc.hinge(374, 375, horizontal = false, separating = false)
        assertNull(flat)
        for ((width, height) in listOf(749 to 826, 826 to 749)) {
            val layout = calc.calculate(width, height, 0, flat)
            assertEquals(Posture.INNER_EXPANDED, layout.posture)
            assertTrue(layout.dualPaneAllowed && layout.stackedAllowed)
            assertFalse(layout.dockTree)
        }
        assertFalse(calc.calculate(659, 519, 0).dualPaneAllowed)
        assertTrue(calc.calculate(660, 519, 0).dualPaneAllowed)
        assertFalse(calc.calculate(660, 519, 0).stackedAllowed)
        assertTrue(calc.calculate(600, 520, 0).stackedAllowed)
        assertFalse(calc.calculate(919, 749, 0).dockTree)
        assertTrue(calc.calculate(920, 749, 0).dockTree)
    }

    @Test fun findN6BookAndFlex() {
        assertEquals(Layout(Posture.BOOK_VERTICAL, true, 374, 1, 374),
            calc.calculate(749, 826, 0, calc.hinge(374, 375, false, true)))
        assertEquals(Layout(Posture.FLEX_HORIZONTAL, false, 373, 3, 373),
            calc.calculate(826, 749, 0, calc.hinge(373, 376, true, true)))
    }

    @Test fun splitCycleSkipsUnavailableModes() {
        assertEquals(SplitMode.HORIZONTAL, SplitMode.SINGLE.next(true, true))
        assertEquals(SplitMode.VERTICAL, SplitMode.HORIZONTAL.next(true, true))
        assertEquals(SplitMode.SINGLE, SplitMode.VERTICAL.next(true, true))
        assertEquals(SplitMode.VERTICAL, SplitMode.SINGLE.next(false, true))
        assertEquals(SplitMode.SINGLE, SplitMode.HORIZONTAL.next(true, false))
        assertEquals(SplitMode.SINGLE, SplitMode.SINGLE.next(false, false))
    }

    @Test fun fontSizesSurviveFoldAndReopen() {
        val saved = mutableMapOf<Boolean, Int>()
        val board = WorkbenchController(emptyList(), {}) { inner, size -> saved[inner] = size }
        assertEquals(12, board.fontSp)
        board.zoom(-1)
        board.inner = true
        assertEquals(14, board.fontSp)
        board.zoom(2)
        board.inner = false
        assertEquals(11, board.fontSp)
        val reopened = WorkbenchController(emptyList(), {}, saved.getValue(false), saved.getValue(true))
        assertEquals(11, reopened.fontSp)
        reopened.inner = true
        assertEquals(16, reopened.fontSp)
    }

    @Test fun boundary() {
        assertEquals(Posture.OUTER_SINGLE, calc.calculate(599, 800, 0).posture)
        assertEquals(Posture.INNER_EXPANDED, calc.calculate(600, 800, 0).posture)
    }
    @Test fun bothColumnsFit() {
        assertFalse(calc.calculate(959, 800, 232).dualPaneAllowed)
        assertTrue(calc.calculate(960, 800, 232).dualPaneAllowed)
    }
    @Test fun offCentreHinge() {
        assertFalse(calc.calculate(1200, 800, 232, Hinge(595, 620, false)).dualPaneAllowed)
        assertTrue(calc.calculate(1200, 800, 232, Hinge(596, 620, false)).dualPaneAllowed)
        assertFalse(calc.calculate(983, 800, 232, Hinge(596, 620, false)).dualPaneAllowed)
    }
    @Test fun horizontalWins() {
        assertEquals(Layout(Posture.FLEX_HORIZONTAL, false, 160, 10, 160),
            calc.calculate(1000, 330, 0, Hinge(160, 170, true)))
    }
    @Test fun keyboardCompactsThenFallsBack() {
        val hinge = Hinge(300, 310, true)
        assertTrue(calc.calculate(1000, 469, 0, hinge).compact)
        assertEquals(Posture.OUTER_SINGLE, calc.calculate(1000, 421, 0, hinge).posture)
        assertEquals(0, calc.calculate(1000, 230, 0, hinge).after)
    }
}

class ApprovalTest {
    private val a = AgentV1("a", "p", "panel", null, "codex", Status.blocked, Uint64Dec("7"))
    private val read = ReadAgent("Would you like to run the following command?\n  $ git status\n› 1. Yes, proceed (y)\n  2. No, and tell Codex what to do differently (esc)", false)
    private fun actions(agent: AgentV1 = a, context: ReadAgent = read) = ApprovalParser.actions(agent, context)
    @Test fun explicitMenu() {
        assertEquals(listOf(Key.enter, Key.esc), actions().flatMap { it.keys })
    }
    @Test fun providerMustMatch() {
        assertTrue(actions(a.copy(provider = "claude")).isEmpty())
        assertTrue(actions(a.copy(provider = "codex-fake")).isEmpty())
    }
    @Test fun incomplete() {
        assertTrue(actions(a.copy(sequence = null)).isEmpty())
        assertTrue(actions(a.copy(status = Status.idle)).isEmpty())
        assertTrue(actions(context = read.copy(truncated = true)).isEmpty())
    }
    @Test fun ambiguous() {
        for (text in listOf("blocked", "Proceed? y/n", read.text + "\nagain?", read.text.repeat(2),
            read.text.replace("›", ""), read.text.replace("Yes", "Always"), read.text.replace("git", "\u001b[2Jgit")))
            assertTrue(actions(context = ReadAgent(text, false)).isEmpty())
    }
    @Test fun recheck() {
        val allow = actions().first()
        for (other in listOf(a.copy(sequence = Uint64Dec("8")), a.copy(status = Status.error), a.copy(terminalId = "b")))
            assertFalse(ApprovalParser.validate(a, read, other, read, allow))
        assertFalse(ApprovalParser.validate(a, read, a, read.copy(text = read.text.replace("status", "push")), allow))
        assertFalse(ApprovalParser.validate(a, read, a, read, Approval("允许本次", listOf(Key.down))))
    }
}

class RouterTest {
    private val router = HardwareKeyRouter()
    @Test fun alphabet() {
        for (c in 'a'..'z') assertEquals(Characters((c - 'a' + 1).toChar().toString()),
            router.route(Characters(c.toString()), true, physicalCtrl = true))
    }
    @Test fun stickyOnce() {
        router.toggleCtrl()
        router.toggleAlt()
        assertEquals(Characters("\u001b\u0003"), router.route(Characters("C"), true))
        assertEquals(Characters("C"), router.route(Characters("C"), true))
    }
    @Test fun cancelAndBlur() {
        router.toggleCtrl()
        router.toggleCtrl()
        assertFalse(router.ctrl)
        router.toggleAlt()
        router.clear()
        assertEquals(Fixed(Key.up), router.route(Fixed(Key.up), true))
    }
    @Test fun noDuplicateOrTakeover() {
        val key = Characters("中文")
        assertNull(router.route(key, false))
        assertNull(router.route(key, true, down = false))
        assertNull(router.route(key, true, consumed = true))
        assertEquals(Characters("\u001b中文"), router.route(key, true, physicalAlt = true))
    }
}

class WorkbenchTest {
    private val sent = mutableListOf<WsRequestV1>()
    private val b = WorkbenchController(DeviceScope.entries, sent::add)
    private val snapshot = Json.decodeFromString<SnapshotV1>(fixture("snapshot"))
    private val hello = Hello(1, "c", snapshot.sessionId, 15000, 4)
    private val tag = "\"36\""
    private val a = snapshot.agents[0].terminalId
    private val other = snapshot.agents[1].terminalId
    private val n = Uint64Dec("1")
    private fun observe() {
        b.baseline(hello, snapshot, tag)
        b.restore()
        b.open(a)
        stream(b.active.sid!!, Mode.observe)
    }
    private fun stream(sid: String, mode: Mode) {
        b.push(Opened(sid, mode.name, mode))
        b.push(Frame(sid, mode.name, FrameScreenV1("ansi", true, n, n, n, 80, 24, "", 80, 24)))
    }
    private fun control() {
        observe()
        b.acquire()
        val req = sent.last() as Acquire
        b.reply(req, Ack(req.rid, req.sid, "token"))
        assertFalse(b.writable)
        stream(req.sid, Mode.control)
        assertTrue(b.writable)
    }
    @Test fun backgroundWatchesEventsWithoutControlOrFrames() {
        control()
        val old = b.active.sid
        b.suspendTerminals()
        assertTrue(b.online)
        assertFalse(b.writable)
        assertEquals(old, sent.filterIsInstance<Release>().single().sid)
        assertEquals(old, sent.filterIsInstance<Unsubscribe>().single().sid)
        b.merge(snapshot, tag)
        assertNull(b.active.sid)
        b.resumeTerminals()
        assertNotEquals(old, b.active.sid)
        stream(b.active.sid!!, Mode.observe)
        assertEquals(ControlState.READ_ONLY, b.active.controlState)
    }
    @Test fun exactCursor() {
        val sub = b.baseline(hello, snapshot, tag)
        assertEquals("9007199254740993", sub.after.sequence.value)
        assertEquals(tag, b.etag)
        assertFalse(b.online)
        assertThrows(IllegalStateException::class.java) { b.baseline(hello.copy(sessionId = "bad"), snapshot, tag) }
    }
    @Test fun recoverReadOnly() {
        control()
        b.input("中文")
        val sid = b.active.sid
        b.invalidate(ConnectionState.RECONNECTING)
        assertTrue(b.active.stale && b.active.pendingWriteUnknown)
        b.input("no")
        observe()
        assertNotEquals(sid, b.active.sid)
        assertFalse(b.writable)
        assertEquals(1, sent.filterIsInstance<Input>().size)
    }
    @Test fun foldingPreservesStreamsAndSelectedSplit() {
        observe()
        b.open(other, true)
        val before = sent.toList()
        val active = b.active
        assertEquals(SplitMode.HORIZONTAL, b.visibleMode(true, true))
        b.splitMode = SplitMode.VERTICAL
        assertEquals(SplitMode.SINGLE, b.visibleMode(false, false))
        assertEquals(SplitMode.VERTICAL, b.visibleMode(true, true))
        assertSame(active, b.active)
        assertEquals(before, sent)
    }

    @Test fun dualReleaseAndRouting() {
        control()
        b.open(other, true)
        val right = b.rightPane.sid!!
        stream(right, Mode.observe)
        assertEquals(a, b.leftPane.terminalId)
        b.modifiers(true)
        b.select(PaneSlot.RIGHT)
        assertFalse(b.ctrl)
        assertEquals(b.leftPane.sid, (sent.last() as Release).sid)
        b.key(Characters("x"))
        assertTrue(sent.none { it is Input })
        assertEquals(other, b.active.terminalId)
        assertEquals(right, b.active.latestFrame?.sid)
    }
    @Test fun removedTargetKeepsDraft() {
        control()
        b.draft(a, "local")
        b.draft(other, "other")
        b.merge(snapshot.copy(workspaces = emptyList()), tag)
        b.input("local")
        assertNull(b.active.sid)
        assertEquals(a, b.active.terminalId)
        assertEquals("local", b.draftsByTerminalId[a])
        assertTrue(sent.none { it is Input })
    }
    @Test fun oldStreamIgnored() {
        control()
        val frame = b.active.latestFrame!!
        b.push(frame.copy(streamId = "observe"))
        b.push(frame.copy(sid = "wrong"))
        assertSame(frame, b.active.latestFrame)
    }
    @Test fun noImplicitResize() {
        control()
        b.resize(Grid(100, 30))
        assertTrue(sent.none { it is Resize })
        b.sync(true)
        b.resize(Grid(100, 30))
        b.key(Fixed(Key.tab))
        assertEquals(n, sent.filterIsInstance<Resize>().single().n)
        assertEquals(n.next(), (sent.last() as PressKey).n)
        assertEquals(BigInteger.valueOf(3), b.active.nextSeq)
    }
    @Test fun partialStopsWrites() {
        control()
        b.input("中文")
        val req = sent.last() as Input
        b.reply(req, Ack(req.rid, req.sid, acceptedBytes = 2))
        assertFalse(b.writable)
        assertTrue(b.active.pendingWriteUnknown)
        assertTrue(sent.last() is Release)
    }
    @Test fun lateGrant() {
        observe()
        b.acquire()
        val req = sent.last() as Acquire
        b.back()
        b.reply(req, Ack(req.rid, req.sid, "late"))
        assertFalse(b.writable)
        assertTrue(sent.last() is Release)
    }
    @Test fun busyNeedsConfirmation() {
        observe()
        b.acquire()
        val req = sent.last() as Acquire
        b.reply(req, WsError(req.rid, ErrorCode.BUSY, DeliveryState.none))
        assertTrue(b.dialog is TakeoverConfirm)
        assertFalse(b.writable)
        assertFalse(req.takeover)
    }
    @Test fun gapDisablesWrites() {
        control()
        assertEquals(EventAction.IGNORE, b.event(Event(snapshot.cursor, "old")))
        assertEquals(EventAction.REFRESH, b.event(Event(snapshot.cursor.copy(sequence = snapshot.cursor.sequence.next()), "new")))
        assertEquals(EventAction.RECONNECT, b.event(EventsGap("overflow")))
        assertTrue(b.active.stale)
        assertFalse(b.input("x"))
        assertEquals(ConnectionState.RECONNECTING, b.connectionState)
    }
    @Test fun newEpochInvalidatesSession() {
        control()
        assertEquals(EventAction.RECONNECT, b.event(Event(snapshot.cursor.copy(epoch = "new"), "reset")))
        assertFalse(b.writable)
    }
    @Test fun byteBudgetAndAck() {
        control()
        val chunk = "x".repeat(16384)
        assertFalse(b.input(chunk + "x"))
        repeat(4) { assertTrue(b.input(chunk)) }
        assertFalse(b.input("x"))
        val first = sent.filterIsInstance<Input>().first()
        b.reply(first, Ack(first.rid, first.sid, acceptedBytes = chunk.length))
        assertTrue(b.input("x"))
        assertEquals("5", (sent.last() as Input).n.value)
    }
    @Test fun countBudget() {
        control()
        repeat(32) { assertTrue(b.input("x")) }
        assertFalse(b.input("x"))
    }
    @Test fun olderFrameCannotReplaceLatest() {
        control()
        val frame = b.active.latestFrame!!
        b.push(frame.copy(screen = frame.screen.copy(sequence = Uint64Dec("0"))))
        assertSame(frame, b.active.latestFrame)
    }
    @Test fun historyIsNotWritable() {
        control()
        b.history(b.activePane, "private")
        assertFalse(b.input("x"))
        b.history(b.activePane, null)
        assertTrue(b.writable)
    }
    @Test fun fontBounds() {
        b.zoom(100)
        assertEquals(24, b.fontSp)
        b.zoom(-100)
        assertEquals(10, b.fontSp)
    }
}
