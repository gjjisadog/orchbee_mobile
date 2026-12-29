package com.orchbee.mobile.state

import androidx.compose.runtime.*
import com.orchbee.mobile.net.BridgeRestClient
import com.orchbee.mobile.net.HttpFailure
import com.orchbee.mobile.protocol.*
import kotlinx.coroutines.*

data class DirectoryKey(val workspaceId: String, val path: String)

class ExplorerController(
    private val board: WorkbenchController, private val rest: BridgeRestClient,
    private val scope: CoroutineScope, private val unauthorized: () -> Unit
) {
    var activeWorkspaceId by mutableStateOf<String?>(null)
        private set
    val directories = mutableStateMapOf<DirectoryKey, FileListResponseV1>()
    val expandedDirs = mutableStateMapOf<DirectoryKey, Boolean>()
    val directoryErrors = mutableStateMapOf<DirectoryKey, String>()
    private val jobs = mutableStateMapOf<Any, Job>()
    fun directoryLoading(key: DirectoryKey) = jobs.containsKey(key)

    var searchQuery by mutableStateOf("")
    var searchMode by mutableStateOf("content")
    var caseSensitive by mutableStateOf(false)
    var regex by mutableStateOf(false)
    val searchLoading get() = jobs.containsKey("search")
    var searchResult by mutableStateOf<SearchResponseV1?>(null)
        private set
    var searchError by mutableStateOf<String?>(null)
        private set
    val gitLoading get() = jobs.containsKey("git")
    var gitStatus by mutableStateOf<GitStatusResponseV1?>(null)
        private set
    var gitError by mutableStateOf<String?>(null)
        private set
    val previewLoading get() = jobs.containsKey("preview")
    var fileContent by mutableStateOf<FileContentResponseV1?>(null)
        private set
    var gitDiff by mutableStateOf<GitDiffResponseV1?>(null)
        private set
    var previewError by mutableStateOf<String?>(null)
        private set
    private var previewKey: String? = null
    private var followed: Pair<String?, String?>? = null
    private var inspector: InspectorTab? = null
    private var session: String? = null

    private fun <T> load(key: Any, read: suspend () -> T, error: (String) -> Unit, apply: (T) -> Unit) {
        if (!board.online) return
        jobs.remove(key)?.cancel()
        val task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = read()
                ensureActive()
                apply(result)
            } catch (e: Exception) {
                ensureActive()
                if (e is HttpFailure && e.status == 401) unauthorized()
                else error(when (e) {
                    is HttpFailure -> "读取失败 · HTTP ${e.status}"
                    is IllegalArgumentException -> "路径、查询或响应格式无效"
                    else -> "读取失败，请刷新重试"
                })
            } finally {
                if (jobs[key] === coroutineContext.job) jobs.remove(key)
            }
        }
        jobs[key] = task
        task.start()
    }

    private fun resetInspector() {
        jobs.remove("search")?.cancel()
        jobs.remove("git")?.cancel()
        searchQuery = ""
        searchResult = null
        searchError = null
        gitStatus = null
        gitError = null
        inspector = null
    }
    private fun resetPreview() {
        jobs.remove("preview")?.cancel()
        previewKey = null
        fileContent = null
        gitDiff = null
        previewError = null
    }
    fun clear() {
        jobs.values.toList().forEach { it.cancel() }
        jobs.clear()
        directories.clear()
        expandedDirs.clear()
        directoryErrors.clear()
        resetInspector()
        resetPreview()
        followed = null
        session = null
        activeWorkspaceId = null
    }

    internal fun sync() {
        val data = board.snapshot
        if (!board.online || data == null) return clear()
        if (session != data.sessionId) clear()
        session = data.sessionId
        val ids = data.workspaces.map { it.workspaceId }.toSet()
        for (key in (expandedDirs.keys + directories.keys + directoryErrors.keys + jobs.keys.filterIsInstance<DirectoryKey>())) {
            if (key.workspaceId !in ids) {
                jobs.remove(key)?.cancel()
                expandedDirs.remove(key)
                directories.remove(key)
                directoryErrors.remove(key)
            }
        }
        val tab = board.activeTab
        val target = when (tab) {
            is FilePreviewTab -> tab.workspaceId
            is DiffPreviewTab -> tab.workspaceId
            is TerminalTab -> board.workspaceIds[tab.terminalId]
            null -> null
        }
        val follow = tab?.key to target
        if (followed != follow || activeWorkspaceId !in ids) {
            followed = follow
            changeWorkspace(target ?: activeWorkspaceId?.takeIf { it in ids } ?: ids.firstOrNull())
        }
        val next = board.rightInspectorTab.takeIf { board.rightSidebarOpen }
        if (inspector != next) {
            inspector = next
            when (next) {
                InspectorTab.FILES -> expandDirectory("")
                InspectorTab.GIT -> refreshGit()
                else -> Unit
            }
        }
        if (previewKey != tab?.key) refreshPreview()
    }

    private fun changeWorkspace(id: String?) {
        if (id == activeWorkspaceId) return
        resetInspector()
        activeWorkspaceId = id
    }
    fun selectWorkspace(id: String) {
        if (!board.online || board.snapshot?.workspaces?.any { it.workspaceId == id } != true) return
        changeWorkspace(id)
        sync()
    }
    fun expandDirectory(path: String, refresh: Boolean = false) {
        val id = activeWorkspaceId ?: return
        val key = DirectoryKey(id, path)
        expandedDirs[key] = true
        if (!refresh && (directories.containsKey(key) || directoryLoading(key))) return
        directoryErrors.remove(key)
        load(key, { rest.listFiles(id, path) }, { directoryErrors[key] = it }) { directories[key] = it }
    }
    fun toggleDirectory(path: String) {
        val key = DirectoryKey(activeWorkspaceId ?: return, path)
        if (expandedDirs.remove(key) == null) expandDirectory(path)
    }
    fun refreshDirectory(path: String = "") = expandDirectory(path, refresh = true)

    fun search() {
        val id = activeWorkspaceId ?: return
        val query = searchQuery
        val mode = searchMode
        val sensitive = caseSensitive
        val pattern = regex
        searchResult = null
        searchError = null
        if (query.isEmpty()) {
            jobs.remove("search")?.cancel()
            return
        }
        load("search", { rest.searchWorkspace(id, query, mode, sensitive, pattern) }, { searchError = it }) {
            searchResult = it
        }
    }
    fun refreshGit() {
        val id = activeWorkspaceId ?: return
        gitError = null
        load("git", { rest.gitStatus(id) }, { gitError = it }) { gitStatus = it }
    }
    fun openFile(path: String, highlightLine: Int? = null) {
        board.openTab(FilePreviewTab(activeWorkspaceId ?: return, path, highlightLine))
    }
    fun openDiff(path: String, staged: Boolean) {
        board.openTab(DiffPreviewTab(activeWorkspaceId ?: return, path, staged))
    }
    fun refreshPreview() {
        resetPreview()
        val tab = board.activeTab ?: return
        previewKey = tab.key
        when (tab) {
            is FilePreviewTab -> load("preview", { rest.readFile(tab.workspaceId, tab.path) },
                { previewError = it }) { fileContent = it }
            is DiffPreviewTab -> load("preview", { rest.gitDiff(tab.workspaceId, tab.path, tab.staged) },
                { previewError = it }) { gitDiff = it }
            is TerminalTab -> Unit
        }
    }
}
