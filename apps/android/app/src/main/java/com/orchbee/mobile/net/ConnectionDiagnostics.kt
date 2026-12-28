package com.orchbee.mobile.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.orchbee.mobile.protocol.TlsMode
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

object ConnectionDiagnostics {
    const val vpnHint = "未检测到 VPN，请确认 Tailscale 已登录并连接到主机所在网络。"

    fun isTailscaleHost(origin: String): Boolean {
        val host = origin.toHttpUrlOrNull()?.host?.trimEnd('.') ?: return false
        if (host.endsWith(".ts.net")) return true
        val parts = host.split('.')
        return parts.size == 4 && parts[0] == "100" && parts.all { it.toIntOrNull() in 0..255 } &&
            parts[1].toInt() in 64..127
    }

    fun hasActiveVpn(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return manager.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }

    fun classifyError(origin: String, tlsMode: TlsMode, hasVpn: Boolean, throwable: Throwable): String = when {
        throwable is HttpFailure -> when (throwable.status) {
            400, 404 -> "配对码无效或已过期，请在主机端生成新码并核对地址。"
            401 -> "设备已撤销或授权已过期，请重新配对。"
            403 -> "权限不足，请核对主机端授权。"
            429 -> "请求过于频繁，请稍后重试。"
            else -> "主机返回 HTTP ${throwable.status}，请检查服务状态。"
        }
        throwable is SSLException -> if (tlsMode == TlsMode.ca)
            "HTTPS 证书不受系统信任或域名不匹配，请核对地址和证书链。"
            else "证书、主机名或 SPKI 指纹不匹配，请在主机端核实。"
        !hasVpn && isTailscaleHost(origin) -> vpnHint
        throwable is UnknownHostException -> "无法解析域名，请检查地址、DNS 或 Tailscale MagicDNS。"
        throwable is ConnectException || throwable is SocketTimeoutException ->
            "无法连接，请检查主机是否休眠或离线、服务是否启动以及端口是否放行。"
        else -> "连接失败，请检查网络与主机端服务。"
    }
}
