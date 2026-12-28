package com.orchbee.mobile.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URLDecoder
import java.time.Instant

@Serializable enum class TlsMode { ca, spki }

@Serializable data class PairingPayloadV2(
    val v: Int, val origin: String, val code: String, val expiresAt: String, val tlsMode: TlsMode,
    val spkiSha256: String? = null, val hostLabel: String? = null
) {
    init {
        require(v == 2 && Instant.parse(expiresAt).epochSecond in 1..253402300799L)
        validateEndpoint(origin, spkiSha256, tlsMode)
        validateSecret(code, 16)
        if (hostLabel != null) require(hostLabel.codePointCount(0, hostLabel.length) in 1..80 &&
            hostLabel.none(Char::isISOControl))
    }
}

object PairingUriParser {
    private const val PREFIX = "orchbee://pair?"

    fun parse(raw: String): PairingPayloadV2 {
        if (raw.trimStart().startsWith("{")) {
            val old = Json.decodeFromString<PairingQrV1>(raw)
            return PairingPayloadV2(2, old.origin, old.code, old.expiresAt, TlsMode.spki, old.spkiSha256)
        }
        require(raw.startsWith(PREFIX) && raw.none { it == '#' || it.isWhitespace() || it.isISOControl() })
        val fields = mutableMapOf<Char, String>()
        for (part in raw.substring(PREFIX.length).split('&')) {
            require(part.length >= 2 && part[0] in "votpcen" && part[1] == '=')
            val value = URLDecoder.decode(part.substring(2), "UTF-8")
            require('\uFFFD' !in value && part[0] !in fields)
            fields[part[0]] = value
        }
        fun field(key: Char) = requireNotNull(fields[key])
        val seconds = field('e')
        require(field('v') == "2" && seconds.matches(Regex("[1-9][0-9]{0,11}")))
        return PairingPayloadV2(2, field('o'), field('c'), Instant.ofEpochSecond(seconds.toLong()).toString(),
            TlsMode.valueOf(field('t')), fields['p'], fields['n'])
    }
}
