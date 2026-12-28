package com.orchbee.mobile.protocol

import kotlinx.serialization.*
import kotlinx.serialization.json.JsonClassDiscriminator
import java.math.BigInteger
import java.time.Instant
import java.util.Base64
import okhttp3.HttpUrl.Companion.toHttpUrl

@Serializable @JvmInline
value class Uint64Dec(val value: String) : Comparable<Uint64Dec> {
    init {
        require(value.length in 1..20 && value.all { it in '0'..'9' } &&
            (value.length == 1 || value.first() != '0') && BigInteger(value).bitLength() <= 64)
    }
    override fun compareTo(other: Uint64Dec) = BigInteger(value).compareTo(BigInteger(other.value))
    fun next() = Uint64Dec(BigInteger(value).inc().toString())
}

@Serializable data class Cursor(val epoch: String, val sequence: Uint64Dec) : Comparable<Cursor> {
    override fun compareTo(other: Cursor): Int {
        require(epoch == other.epoch)
        return sequence.compareTo(other.sequence)
    }
}

@Serializable enum class Status { idle, working, blocked, done, error, unknown }
@Serializable enum class DeviceScope { read, write, manage, takeover }
@Serializable enum class DeliveryState { none, partial, unknown, accepted }
@Serializable enum class InputStatus {
    accepted, @SerialName("not-submitted") notSubmitted, rejected,
    @SerialName("partial-accepted") partialAccepted, unknown
}
@Serializable enum class CleanupStatus { @SerialName("not-needed") notNeeded, confirmed, unconfirmed }
@Serializable enum class Confirmation { session, observed, sent, launched }
@Serializable enum class Direction { left, right, up, down }
@Serializable enum class Key { esc, tab, enter, up, down, left, right, @SerialName("ctrl+c") ctrlC }
@Serializable enum class CollectionKind { workspaces, tabs, panels }
@Serializable enum class TargetKind { workspace, tab, panel, terminal }
@Serializable enum class CloseState { closed, pending, unknown }
@Serializable enum class ErrorCode {
    BAD_REQUEST, UNAUTHORIZED, FORBIDDEN, NOT_FOUND, CONFLICT, BUSY, STALE_WRITE,
    PARTIAL, UNKNOWN, CLEANUP_UNKNOWN, RATE_LIMITED, PAYLOAD_TOO_LARGE, PROTOCOL_ERROR,
    UPSTREAM_UNAVAILABLE, UPSTREAM_TIMEOUT
}

@Serializable data class AgentV1(
    val terminalId: String, val presentationId: String, val panelId: String, val name: String?,
    val provider: String, val status: Status, val sequence: Uint64Dec?
)

@OptIn(ExperimentalSerializationApi::class)
@JsonClassDiscriminator("kind")
@Serializable sealed interface NodeV1

@Serializable @SerialName("split")
data class SplitNode(val orientation: String, val children: List<NodeV1>) : NodeV1 {
    init { require(children.size == 2) }
}
@Serializable @SerialName("panel")
data class PanelNode(val panelId: String, val terminals: List<Binding>) : NodeV1

@Serializable data class Binding(val presentationId: String, val terminalId: String)
@Serializable data class TabV1(val tabId: String, val label: String, val root: NodeV1)
@Serializable data class WorkspaceV1(val workspaceId: String, val label: String, val tabs: List<TabV1>)
@Serializable data class SnapshotV1(val sessionId: String, val revision: Uint64Dec, val cursor: Cursor, val agents: List<AgentV1>, val workspaces: List<WorkspaceV1>)
@Serializable data class SuccessEnvelope<T>(val requestId: String, val data: T)
@Serializable data class ErrorEnvelope(val requestId: String, val error: BridgeError)
@Serializable data class BridgeError(val code: ErrorCode, val message: String, val retryable: Boolean, val delivery: DeliveryState)
@Serializable data class Health(val v: Int, val ready: Boolean) {
    init { require(v == 1) }
}

fun validateEndpoint(origin: String, spkiSha256: String?, tlsMode: TlsMode = TlsMode.spki) {
    require(origin.none { it.isISOControl() || it.isWhitespace() })
    require(Regex("""https://[^/?#@\s\\%]+""").matches(origin) && origin.toHttpUrl().isHttps)
    if (tlsMode == TlsMode.ca) {
        require(spkiSha256 == null)
        return
    }
    val pin = Base64.getDecoder().decode(requireNotNull(spkiSha256))
    require(pin.size == 32 && Base64.getEncoder().encodeToString(pin) == spkiSha256)
}

internal fun validateSecret(value: String, min: Int) {
    val decoded = Base64.getUrlDecoder().decode(value)
    require(decoded.size >= min && Base64.getUrlEncoder().withoutPadding().encodeToString(decoded) == value)
}

private fun label(value: String) {
    require(value.isNotBlank() && value.codePointCount(0, value.length) <= 80 &&
        !value.trimStart().startsWith("-") && value.none(Char::isISOControl))
}

fun inputText(value: String) = require(value.toByteArray().size in 1..16384)

@Serializable class PairingQrV1(
    val v: Int, val origin: String, val spkiSha256: String, val code: String, val expiresAt: String
) {
    init {
        require(v == 1 && expiresAt.endsWith("Z"))
        Instant.parse(expiresAt)
        validateEndpoint(origin, spkiSha256)
        validateSecret(code, 16)
    }
}
@Serializable class PairRequest(val code: String, val deviceName: String) {
    init { validateSecret(code, 16); label(deviceName) }
}
@Serializable class PairedDevice(
    val deviceId: String, val token: String, val scopes: List<DeviceScope>, val expiresAt: String
) {
    init { validateSecret(token, 32); Instant.parse(expiresAt) }
}
@Serializable class Empty
@Serializable data class Revoked(val revoked: Boolean) { init { require(revoked) } }
@Serializable data class Agents(val agents: List<AgentV1>)
@Serializable data class ReadAgentRequest(val lines: Int = 40) { init { require(lines in 1..500) } }
@Serializable data class ReadAgent(val text: String, val truncated: Boolean) {
    init { require(text.toByteArray().size <= 65536) }
}
@Serializable data class StartAgentRequest(val program: String, val panelId: String, val task: String? = null) {
    init {
        require(program.matches(Regex("[a-z0-9][a-z0-9._-]{0,31}")))
        task?.let(::inputText)
    }
}
@Serializable data class SendAgentRequest(val text: String) { init { inputText(text) } }
@Serializable data class SendKeysRequest(val keys: List<Key>, val expectedStatus: Status, val expectedSequence: Uint64Dec) {
    init { require(keys.size in 1..64) }
}
@Serializable data class CreateWorkspaceRequest(val label: String) { init { label(label) } }
@Serializable data class CreateTabRequest(val workspaceId: String, val label: String) { init { label(label) } }
@Serializable data class CloseTarget(val kind: TargetKind, val id: String, val label: String?)
@Serializable data class Started(val panelId: String, val terminalId: String? = null, val confirmation: Confirmation, val interactiveReady: Boolean)
@Serializable data class Sent(val state: Status, val inputStatus: InputStatus)
@Serializable data class KeysSent(val inputStatus: InputStatus, val recordsAccepted: Int, val cleanupStatus: CleanupStatus)
@Serializable data class CreatePanelRequest(val panelId: String, val direction: Direction)
@Serializable data class CreatedWorkspace(val workspaceId: String)
@Serializable data class CreatedTab(val tabId: String)
@Serializable data class CreatedPanel(val panelId: String)
@Serializable data class ClosePreview(val targets: List<CloseTarget>, val revision: Uint64Dec, val confirmId: String)
@Serializable data class CloseRequest(val confirmId: String)
@Serializable data class Closed(val state: CloseState, val operationId: String? = null)
