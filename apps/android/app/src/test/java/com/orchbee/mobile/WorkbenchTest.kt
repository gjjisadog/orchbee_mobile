package com.orchbee.mobile

import com.orchbee.mobile.foldable.*
import com.orchbee.mobile.input.*
import com.orchbee.mobile.protocol.*
import com.orchbee.mobile.state.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.math.BigInteger
import kotlinx.coroutines.*
import com.orchbee.mobile.net.BridgeRestClient
import okhttp3.CertificatePinner
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import java.util.concurrent.TimeUnit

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

    @Test fun sidebarBreakpoints() {
        assertFalse(calc.calculate(599, 800).sidebarsExclusive)
        for (w in listOf(600, 749, 826, 959)) {
            val layout = calc.calculate(w, 800, leftSidebarWidthDp = 400, rightSidebarWidthDp = 400)
            assertTrue(layout.sidebarsExclusive)
            assertFalse(layout.threePaneAllowed)
            assertEquals(300, layout.leftSidebarWidthDp)
            assertEquals(minOf(340, (w * .45).toInt()), layout.rightSidebarWidthDp)
        }
        val wide = calc.calculate(960, 700, leftSidebarWidthDp = 100, rightSidebarWidthDp = 400)
        assertTrue(wide.threePaneAllowed)
        assertFalse(wide.sidebarsExclusive)
        assertEquals(196, wide.leftSidebarWidthDp)
        assertEquals(380, wide.rightSidebarWidthDp)
        val book = calc.calculate(1000, 800, hinge = Hinge(820, 830, false))
        assertFalse(book.threePaneAllowed)
        assertEquals(170, book.rightSidebarWidthDp)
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
    @Test fun inlineDebouncesAndIgnoresOldContexts() = runBlocking {
        val calls = mutableListOf<String>()
        val loader = InlineApprovalController(this, { fail("Unexpected 401") }) { id ->
            calls.add(id)
            read
        }
        loader.sync(a.copy(terminalId = "previous"))
        loader.sync(a)
        loader.sync(a)
        assertTrue(loader.state!!.loading)
        withTimeout(2000) { while (loader.state!!.loading) delay(10) }
        val first = loader.state!!
        assertEquals(actions(), first.actions)
        loader.sync(a.copy())
        assertSame(first, loader.state)
        assertEquals(listOf("a"), calls)
        loader.sync(a.copy(sequence = Uint64Dec("8")))
        assertTrue(loader.state!!.actions.isEmpty())
        loader.sync(null)
        assertNull(loader.state)
        assertEquals(listOf("a"), calls)
    }

    @Test fun inlineRequestBindsSequenceAndExactPrompt() {
        val allow = actions().first()
        val request = ApprovalParser.request(a, read, a, read, allow)!!
        assertEquals(a.sequence, request.expectedSequence)
        assertEquals(Status.blocked, request.expectedStatus)
        assertEquals(listOf(Key.enter), request.keys)
        assertNull(ApprovalParser.request(a, read, a.copy(sequence = Uint64Dec("8")), read, allow))
        assertNull(ApprovalParser.request(a, read, a, read.copy(truncated = true), allow))
        assertNull(ApprovalParser.request(a, read, a, read.copy(text = "Press enter"), allow))
        assertNull(ApprovalParser.request(a, read, a, read, allow.copy(keys = listOf(Key.enter, Key.enter))))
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
    @Test fun sidebarCoordinationAndPreferences() {
        val calc = FoldableLayoutCalculator
        val narrow = calc.calculate(749, 826)
        val wide = calc.calculate(960, 826)
        assertTrue(b.leftSidebarFlatMode && b.leftSidebarOpen && !b.rightSidebarOpen)
        b.openRightSidebar(InspectorTab.SEARCH, narrow.sidebarsExclusive)
        assertTrue(b.rightSidebarOpen && !b.leftSidebarOpen)
        assertEquals(InspectorTab.SEARCH, b.rightInspectorTab)
        b.toggleLeftSidebar(true)
        assertTrue(b.leftSidebarOpen && !b.rightSidebarOpen)
        b.toggleRightSidebar(wide.sidebarsExclusive)
        assertEquals(SidebarVisibility(true, true), b.visibleSidebars(wide))
        assertEquals(SidebarVisibility(false, true), b.visibleSidebars(narrow))
        val flex = calc.calculate(980, 800, hinge = Hinge(390, 410, true))
        assertEquals(SidebarVisibility(false, false), b.visibleSidebars(flex))
        assertEquals(SidebarVisibility(true, true), b.visibleSidebars(wide))
        assertFalse(b.keyBarExpanded)
        var saved: Triple<Int, Int, Boolean>? = null
        b.saveLayout = { l, r, keys -> saved = Triple(l, r, keys) }
        b.leftSidebarWidthDp = 500
        b.rightSidebarWidthDp = 100
        b.keyBarExpanded = true
        assertEquals(Triple(300, 240, true), saved)
    }

    @Test fun previewReleasesControlAndTabsAreLocal() {
        control()
        val id = snapshot.workspaces.single().workspaceId
        val terminal = b.activeTab as TerminalTab
        assertEquals(a, terminal.terminalId)
        assertEquals(ComposerMode.TERMINAL_CONTROL, b.composerMode)
        b.openTab(FilePreviewTab(id, "a.kt", 4))
        assertTrue(sent.last() is Release)
        assertFalse(b.input("no"))
        assertNull(b.activeAgent)
        assertNull(b.active.leaseId)
        b.openTab(FilePreviewTab(id, "a.kt", 9))
        assertEquals(2, b.openTabs.size)
        assertEquals(9, (b.activeTab as FilePreviewTab).highlightLine)
        b.openTab(DiffPreviewTab(id, "a.kt", false))
        b.openTab(DiffPreviewTab(id, "a.kt", true))
        assertEquals(4, b.openTabs.size)
        b.selectTab(terminal.key)
        assertTrue(b.terminalVisible)
        assertFalse(b.writable)
        assertEquals(ComposerMode.AGENT_CHAT, b.composerMode)
        b.closeTab(terminal.key)
        assertTrue(b.activeTab is DiffPreviewTab)
        assertTrue(sent.all { it is Subscribe || it is Unsubscribe || it is Acquire || it is Release })
    }

    @Test fun stageLimitAndSplitActivation() {
        observe()
        b.open(other, true)
        assertEquals(other, (b.activeTab as TerminalTab).terminalId)
        b.select(PaneSlot.LEFT)
        assertEquals(a, (b.activeTab as TerminalTab).terminalId)
        val workspace = snapshot.workspaces.single().workspaceId
        repeat(6) { b.openTab(FilePreviewTab(workspace, "$it.kt")) }
        b.selectTab(b.openTabs.first().key)
        b.openTab(FilePreviewTab(workspace, "last.kt"))
        assertEquals(8, b.openTabs.size)
        assertEquals(a, b.openTabs.filterIsInstance<TerminalTab>().single().terminalId)
        assertNull(b.rightPane.terminalId)
        b.merge(snapshot.copy(workspaces = emptyList()), tag)
        assertTrue(b.openTabs.isEmpty())
        assertNull(b.activeTabKey)
    }

    @Test fun composerFallbackAndLateLease() {
        observe()
        assertEquals(ComposerMode.AGENT_CHAT, b.composerMode)
        b.setComposerMode(ComposerMode.TERMINAL_CONTROL)
        val acquire = sent.last() as Acquire
        b.openTab(DiffPreviewTab(snapshot.workspaces.single().workspaceId, "a", false))
        b.reply(acquire, Ack(acquire.rid, acquire.sid, "late"))
        assertFalse(b.writable)
        assertTrue(sent.last() is Release)
        b.merge(snapshot.copy(agents = emptyList()), tag)
        b.open(a)
        assertEquals(ComposerMode.TERMINAL_DIRECT, b.composerMode)
    }

    @Test fun inspectorFollowsTerminalAndRespectsManualSelection() = runBlocking {
        val client = BridgeRestClient("https://example.invalid", "A".repeat(43) + "=")
        val explorer = ExplorerController(b, client, this) { fail("Unexpected 401") }
        b.stageChanged = explorer::sync
        val first = snapshot.workspaces.single()
        val second = WorkspaceV1("second", first.label, listOf(TabV1("tab", "tab",
            PanelNode("panel", listOf(Binding("binding", "other"))))))
        val data = snapshot.copy(workspaces = listOf(first, second))
        b.baseline(hello, data, tag)
        b.restore()
        b.open("other")
        assertEquals("second", explorer.activeWorkspaceId)
        explorer.selectWorkspace(first.workspaceId)
        b.merge(data, tag)
        assertEquals(first.workspaceId, explorer.activeWorkspaceId)
        explorer.selectWorkspace("missing")
        assertEquals(first.workspaceId, explorer.activeWorkspaceId)
        b.open(a)
        b.open("other")
        assertEquals("second", explorer.activeWorkspaceId)
        explorer.searchQuery = "private"
        b.merge(snapshot, tag)
        assertEquals(first.workspaceId, explorer.activeWorkspaceId)
        assertTrue(explorer.searchQuery.isEmpty())
        b.invalidate(ConnectionState.OFFLINE)
        assertNull(explorer.activeWorkspaceId)
    }

    @Test fun explorerLoadsAndClearsStaleWork() = runBlocking {
        val leaf = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        MockWebServer().use { server ->
            server.useHttps(HandshakeCertificates.Builder().heldCertificate(leaf).build().sslSocketFactory(), false)
            server.start()
            val rest = BridgeRestClient(server.url("/").toString().dropLast(1),
                CertificatePinner.pin(leaf.certificate).substringAfter("/"),
                PairedDevice("device", "A".repeat(43), listOf(DeviceScope.read), "2030-01-01T00:00:00Z"))
            val explorer = ExplorerController(b, rest, this) { fail("Unexpected 401") }
            b.stageChanged = explorer::sync
            fun enqueue(key: String, delayMs: Long = 0) {
                server.enqueue(MockResponse().setBody("""{"requestId":"1","data":${explorerFixture[key]}}""")
                    .setBodyDelay(delayMs, TimeUnit.MILLISECONDS))
            }
            suspend fun waitUntil(done: () -> Boolean) = withTimeout(3000) { while (!done()) delay(10) }
            observe()
            val id = snapshot.workspaces.single().workspaceId
            assertEquals(id, explorer.activeWorkspaceId)
            val dir = DirectoryKey(id, "src")
            enqueue("files")
            explorer.toggleDirectory("src")
            waitUntil { !explorer.directoryLoading(dir) }
            assertEquals("main.ts", explorer.directories[dir]!!.entries.single().name)
            explorer.toggleDirectory("src")
            assertFalse(explorer.expandedDirs.containsKey(dir))
            explorer.toggleDirectory("src")
            assertEquals(1, server.requestCount)
            enqueue("search")
            explorer.searchQuery = "port"
            explorer.search()
            waitUntil { !explorer.searchLoading }
            val group = explorer.searchResult!!.groups.single()
            enqueue("file")
            explorer.openFile(group.path, group.matches.single().line)
            waitUntil { !explorer.previewLoading }
            assertEquals("ts", explorer.fileContent!!.language)
            assertEquals(1, (b.activeTab as FilePreviewTab).highlightLine)
            enqueue("gitStatus")
            b.openRightSidebar(InspectorTab.GIT, true)
            waitUntil { !explorer.gitLoading }
            val change = explorer.gitStatus!!.unstaged.single()
            enqueue("gitDiff")
            explorer.openDiff(change.path, change.staged)
            waitUntil { !explorer.previewLoading }
            assertFalse(explorer.gitDiff!!.binary)
            assertNull(explorer.fileContent)
            server.enqueue(MockResponse().setResponseCode(403))
            explorer.refreshGit()
            waitUntil { !explorer.gitLoading }
            assertTrue(explorer.gitError!!.contains("403"))
            enqueue("gitDiff", 150)
            explorer.refreshPreview()
            waitUntil { server.requestCount == 7 }
            b.invalidate(ConnectionState.OFFLINE)
            delay(250)
            assertNull(explorer.activeWorkspaceId)
            assertNull(explorer.gitDiff)
            assertNull(explorer.gitStatus)
            assertNull(explorer.searchResult)
            assertTrue(explorer.directories.isEmpty())
            assertFalse(explorer.previewLoading)
        }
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
