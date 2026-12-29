package com.orchbee.mobile.protocol

import kotlinx.serialization.Serializable

internal fun checkRelativePath(path: String, root: Boolean = false) {
    require(path.length <= 1024 && path.none { it == '\\' || it.isISOControl() })
    require(root && path.isEmpty() || path.split('/').all { it.isNotEmpty() && it != "." && it != ".." })
}

private fun checkWorkspace(id: String) = require(id.isNotEmpty() && id.none(Char::isISOControl))
private fun checkCount(value: Long?) = require(value == null || value in 0..9007199254740991L)
private val gitCodes = setOf("M", "A", "D", "R", "U", "?")

@Serializable data class FileEntryV1(
    val name: String, val path: String, val kind: String, val size: Long?, val gitStatus: String? = null
) {
    init {
        checkRelativePath(name)
        checkRelativePath(path)
        require('/' !in name && (kind == "file" || kind == "dir"))
        checkCount(size)
        require(gitStatus == null || gitStatus in gitCodes)
    }
}

@Serializable data class FileListResponseV1(
    val workspaceId: String, val path: String, val entries: List<FileEntryV1>, val truncated: Boolean
) {
    init {
        checkWorkspace(workspaceId)
        checkRelativePath(path, root = true)
        require(entries.size <= 500)
    }
}

@Serializable data class FileContentResponseV1(
    val workspaceId: String, val path: String, val binary: Boolean, val size: Long,
    val text: String?, val lineCount: Long, val truncated: Boolean, val language: String?
) {
    init {
        checkWorkspace(workspaceId)
        checkRelativePath(path)
        checkCount(size)
        checkCount(lineCount)
    }
}

@Serializable data class SearchMatchV1(val line: Int, val column: Int, val endColumn: Int, val preview: String) {
    init {
        require(line > 0 && column > 0 && endColumn >= column)
        require(preview.length <= 400 && preview.none { it == '\r' || it == '\n' })
    }
}

@Serializable data class SearchFileGroupV1(val path: String, val matches: List<SearchMatchV1>) {
    init {
        checkRelativePath(path)
        require(matches.size <= 200)
    }
}

@Serializable data class SearchResponseV1(
    val workspaceId: String, val query: String, val mode: String,
    val groups: List<SearchFileGroupV1>, val totalMatches: Int, val truncated: Boolean
) {
    init {
        checkWorkspace(workspaceId)
        require(query.isNotEmpty() && (mode == "content" || mode == "filename"))
        require(groups.size <= 200 && totalMatches in 0..200)
    }
}

@Serializable data class GitFileChangeV1(
    val path: String, val status: String, val staged: Boolean, val origPath: String? = null,
    val additions: Long? = null, val deletions: Long? = null
) {
    init {
        checkRelativePath(path)
        if (origPath != null) checkRelativePath(origPath)
        require(status in gitCodes)
        checkCount(additions)
        checkCount(deletions)
    }
}

@Serializable data class GitStatusResponseV1(
    val workspaceId: String, val isRepo: Boolean, val branch: String?, val head: String?,
    val ahead: Long, val behind: Long, val staged: List<GitFileChangeV1>, val unstaged: List<GitFileChangeV1>,
    val untracked: List<GitFileChangeV1>, val truncated: Boolean
) {
    init {
        checkWorkspace(workspaceId)
        checkCount(ahead)
        checkCount(behind)
        require(maxOf(staged.size, unstaged.size, untracked.size) <= 500)
    }
}

@Serializable data class GitDiffResponseV1(
    val workspaceId: String, val path: String, val staged: Boolean, val binary: Boolean,
    val diff: String, val truncated: Boolean
) {
    init {
        checkWorkspace(workspaceId)
        checkRelativePath(path)
    }
}
