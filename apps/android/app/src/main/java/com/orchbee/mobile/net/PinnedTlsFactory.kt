package com.orchbee.mobile.net

import com.orchbee.mobile.protocol.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.net.ssl.*

object PinnedTlsFactory {
    fun create(origin: String, spkiSha256: String?, tlsMode: TlsMode = TlsMode.spki): OkHttpClient {
        validateEndpoint(origin, spkiSha256, tlsMode)
        val endpoint = origin.toHttpUrl()
        val builder = OkHttpClient.Builder()
            .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .readTimeout(40, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val request = chain.request()
                val url = request.url
                require(url.isHttps && url.host == endpoint.host && url.port == endpoint.port)
                chain.proceed(request.newBuilder().removeHeader("Sec-WebSocket-Extensions").build())
            }
        if (tlsMode == TlsMode.ca) return builder.build()
        val expected = Base64.getDecoder().decode(spkiSha256)
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
                throw CertificateException("Client certificates unsupported")
            }

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                val leaf = chain.firstOrNull() ?: throw CertificateException("Missing leaf")
                leaf.checkValidity()
                val digest = MessageDigest.getInstance("SHA-256").digest(leaf.publicKey.encoded)
                if (!MessageDigest.isEqual(expected, digest)) throw CertificateException("SPKI mismatch")
            }
        }
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        // Keep OkHttp's SAN-only DNS/IP hostname verifier for the pinned leaf.
        return builder.sslSocketFactory(tls.socketFactory, trust).build()
    }
}
