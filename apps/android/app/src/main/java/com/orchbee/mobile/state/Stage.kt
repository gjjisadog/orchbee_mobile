package com.orchbee.mobile.state

import com.orchbee.mobile.protocol.checkRelativePath

sealed interface StageTab { val key: String }
data class TerminalTab(val terminalId: String, val title: String) : StageTab {
    override val key get() = "terminal:$terminalId"
}
data class FilePreviewTab(val workspaceId: String, val path: String, val highlightLine: Int? = null) : StageTab {
    init {
        checkRelativePath(path)
        require(highlightLine == null || highlightLine > 0)
    }
    override val key get() = "file:${workspaceId.length}:$workspaceId:$path"
}
data class DiffPreviewTab(val workspaceId: String, val path: String, val staged: Boolean) : StageTab {
    init { checkRelativePath(path) }
    override val key get() = "diff:$staged:${workspaceId.length}:$workspaceId:$path"
}

enum class InspectorTab { FILES, SEARCH, GIT }
enum class ComposerMode { AGENT_CHAT, TERMINAL_DIRECT, TERMINAL_CONTROL }
data class SidebarVisibility(val left: Boolean, val right: Boolean)
