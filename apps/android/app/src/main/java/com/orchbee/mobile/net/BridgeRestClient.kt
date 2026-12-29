package com.orchbee.mobile.net

import com.orchbee.mobile.protocol.*
import kotlinx.coroutines.*
import kotlinx.serialization.*
import kotlinx.serialization.json.Json
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okio.BufferedSink
import java.io.IOException
import java.util.UUID

class HttpFailure(val status: Int, val envelope: ErrorEnvelope?) : IOException("HTTP $status")
data class VersionedSnapshot(val snapshot: SnapshotV1, val etag: String)

class BridgeRestClient(private val origin: String, pin: String?, private val device: PairedDevice? = null,
                       tlsMode: TlsMode = TlsMode.spki) {
    constructor(credentials: Credentials) : this(credentials.origin, credentials.spkiSha256, credentials.device, credentials.tlsMode)
    private val http = PinnedTlsFactory.create(origin, pin, tlsMode)
    private val reads = http.newBuilder().retryOnConnectionFailure(true).build()
    @Volatile private var etag: String? = null

    private fun id(value: String): String {
        require(value.matches(Regex("[a-zA-Z0-9_][a-zA-Z0-9_-]*")))
        return value
    }

    private suspend inline fun <reified T> call(
        path: String, body: String? = null, delete: Boolean = false, match: String? = null,
        key: UUID = UUID.randomUUID(), query: Map<String, String> = emptyMap()
    ): T = withContext(Dispatchers.IO) {
        val url = "$origin/v1/$path".toHttpUrl().newBuilder()
        for ((name, value) in query) url.addQueryParameter(name, value)
        val request = Request.Builder().url(url.build()).apply {
            if (path != "health" && path != "pair") {
                header("Authorization", "Bearer " + checkNotNull(device).token)
            }
            if (delete) delete()
            if (body != null) {
                require(body.toByteArray().size <= 131072)
                // A 503 Retry-After: 0 must never replay a write.
                post(object : RequestBody() {
                    override fun contentType() = "application/json".toMediaType()
                    override fun isOneShot() = true
                    override fun writeTo(sink: BufferedSink) { sink.writeUtf8(body) }
                })
                if (path != "pair") {
                    header("Idempotency-Key", key.toString())
                    header("If-Match", checkNotNull(match ?: etag))
                }
            }
        }.build()
        (if (request.method == "GET") reads else http).newCall(request).execute().use { response ->
            val raw = response.body!!.string()
            if (!response.isSuccessful && !(path == "health" && response.code == 503)) {
                throw HttpFailure(response.code, runCatching { Json.decodeFromString<ErrorEnvelope>(raw) }.getOrNull())
            }
            val data = Json.decodeFromString<SuccessEnvelope<T>>(raw).data
            if (data is SnapshotV1) {
                val tag = "\"${data.revision.value}\""
                check(response.header("ETag") == tag)
                etag = tag
            }
            data
        }
    }

    suspend fun health() = call<Health>("health")
    suspend fun pair(request: PairRequest) = call<PairedDevice>("pair", Json.encodeToString(request))
    suspend fun revoke() = call<Revoked>("devices/" + id(checkNotNull(device).deviceId), delete = true)
    suspend fun snapshot(): VersionedSnapshot {
        val data = call<SnapshotV1>("snapshot")
        return VersionedSnapshot(data, "\"${data.revision.value}\"")
    }
    suspend fun agents() = call<Agents>("agents")
    suspend fun agent(terminalId: String) = call<AgentV1>("agents/${id(terminalId)}")
    suspend fun read(terminalId: String, query: ReadAgentRequest = ReadAgentRequest()) =
        call<ReadAgent>("agents/${id(terminalId)}/read?lines=${query.lines}")

    suspend fun listFiles(workspaceId: String, path: String = ""): FileListResponseV1 {
        checkRelativePath(path, root = true)
        return call<FileListResponseV1>("workspaces/${id(workspaceId)}/files", query = mapOf("path" to path))
            .also { check(it.workspaceId == workspaceId && it.path == path) }
    }

    suspend fun readFile(workspaceId: String, path: String, maxBytes: Int = 262144): FileContentResponseV1 {
        checkRelativePath(path)
        require(maxBytes in 1..262144)
        return call<FileContentResponseV1>("workspaces/${id(workspaceId)}/file",
            query = mapOf("path" to path, "maxBytes" to maxBytes.toString()))
            .also { check(it.workspaceId == workspaceId && it.path == path) }
    }

    suspend fun searchWorkspace(workspaceId: String, query: String, mode: String = "content",
        caseSensitive: Boolean = false, regex: Boolean = false, limit: Int = 100): SearchResponseV1 {
        require(query.length in 1..1024 && limit in 1..200 && (mode == "content" || mode == "filename"))
        return call<SearchResponseV1>("workspaces/${id(workspaceId)}/search", query = mapOf(
            "q" to query, "mode" to mode, "caseSensitive" to caseSensitive.toString(),
            "regex" to regex.toString(), "limit" to limit.toString()))
            .also { check(it.workspaceId == workspaceId && it.query == query && it.mode == mode) }
    }

    suspend fun gitStatus(workspaceId: String): GitStatusResponseV1 =
        call<GitStatusResponseV1>("workspaces/${id(workspaceId)}/git/status")
            .also { check(it.workspaceId == workspaceId) }

    suspend fun gitDiff(workspaceId: String, path: String, staged: Boolean = false): GitDiffResponseV1 {
        checkRelativePath(path)
        return call<GitDiffResponseV1>("workspaces/${id(workspaceId)}/git/diff",
            query = mapOf("path" to path, "staged" to staged.toString()))
            .also { check(it.workspaceId == workspaceId && it.path == path && it.staged == staged) }
    }

    suspend fun start(request: StartAgentRequest, match: String? = null, key: UUID = UUID.randomUUID()) =
        call<Started>("agents/start", Json.encodeToString(request), match = match, key = key)
    suspend fun send(terminalId: String, request: SendAgentRequest, match: String? = null, key: UUID = UUID.randomUUID()) =
        call<Sent>("agents/${id(terminalId)}/send", Json.encodeToString(request), match = match, key = key)
    suspend fun sendKeys(terminalId: String, request: SendKeysRequest, match: String? = null, key: UUID = UUID.randomUUID()) =
        call<KeysSent>("agents/${id(terminalId)}/send-keys", Json.encodeToString(request), match = match, key = key)
    suspend fun createWorkspace(request: CreateWorkspaceRequest, match: String? = null, key: UUID = UUID.randomUUID()) =
        call<CreatedWorkspace>("workspaces", Json.encodeToString(request), match = match, key = key)
    suspend fun createTab(request: CreateTabRequest, match: String? = null, key: UUID = UUID.randomUUID()) =
        call<CreatedTab>("tabs", Json.encodeToString(request), match = match, key = key)
    suspend fun createPanel(request: CreatePanelRequest, match: String? = null, key: UUID = UUID.randomUUID()) =
        call<CreatedPanel>("panels", Json.encodeToString(request), match = match, key = key)
    suspend fun closePreview(collection: CollectionKind, resource: String, match: String? = null, key: UUID = UUID.randomUUID()) =
        call<ClosePreview>("${collection}/${id(resource)}/close-preview", "{}", match = match, key = key)
    suspend fun close(collection: CollectionKind, resource: String, request: CloseRequest, match: String? = null, key: UUID = UUID.randomUUID()) =
        call<Closed>("${collection}/${id(resource)}/close", Json.encodeToString(request), match = match, key = key)
}
