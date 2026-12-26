package cn.rmshadows.textsend.viewmodels

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import cn.rmshadows.textsend.R
import cn.rmshadows.textsend.LanDiscover
import cn.rmshadows.textsend.LanSocket
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import protocol.TsClient
import protocol.TsPeer
import protocol.TsUri
import protocol.TsServer
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import utils.Constant.Companion.TAG
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException


internal fun parseServerCode(raw: String?): TsUri? {
    if (raw.isNullOrBlank()) return null
    return try {
        TsUri.parse(raw).takeIf { it.port in 1..65535 }
    } catch (_: IllegalArgumentException) {
        null
    }
}

// 沿用已成功扫码的 paired-<编码地址>-<端口> 文件，兼容上个版本。
internal fun lastPairing(dir: File): TsUri? {
    val file = dir.listFiles()?.filter { it.isFile && it.name.startsWith("paired-") }
        ?.maxByOrNull { it.lastModified() } ?: return null
    val address = file.name.removePrefix("paired-")
    val port = address.substringAfterLast('-').toIntOrNull() ?: return null
    return runCatching {
        val host = URLDecoder.decode(address.substringBeforeLast('-'), "UTF-8")
        parseServerCode(TsUri.format(host, port, file.readText()))?.takeUnless { it.pinMode }
    }.getOrNull()
}

class ClientFragmentViewModel(application: Application) : AndroidViewModel(application) {
    private val failures = Channel<String>(Channel.BUFFERED)
    val errors = failures.receiveAsFlow()

    private var autoConnect = true

    init {
        restorePairing(0)
    }

    private fun restorePairing(waitMs: Long) {
        viewModelScope.launch {
            delay(waitMs)
            val uri = withContext(Dispatchers.IO) {
                lastPairing(getApplication<Application>().noBackupFilesDir)
            } ?: return@launch
            if (!autoConnect || TsServer.isRunningCurrent() || TsClient.state.value.active) return@launch
            connect(TsUri.format(uri.host, uri.port, uri.k), afterScan = true, saved = true,
                retryMs = (waitMs * 2).coerceIn(2000L, 30000L))
        }
    }

    private fun pairingFile(host: String, port: Int) = File(
        getApplication<Application>().noBackupFilesDir,
        "paired-" + java.net.URLEncoder.encode(host.lowercase(), "UTF-8") + "-$port"
    )

    fun connectPaired(host: String, port: Int): Boolean {
        val key = runCatching { pairingFile(host, port).readText() }.getOrNull() ?: return false
        val raw = TsUri.format(host, port, key)
        if (parseServerCode(raw)?.pinMode != false) return false
        connect(raw, afterScan = true, saved = true)
        return true
    }

    fun connect(raw: String?, afterScan: Boolean = false, saved: Boolean = false, retryMs: Long = 0) {
        if (retryMs == 0L) autoConnect = false
        val app = getApplication<Application>()
        val uri = parseServerCode(raw)
            ?: return reportFail(app.getString(R.string.L_scan_a_current_ts_code))
        val session = TsClient.begin(uri.host, uri.port, scanned = afterScan)
            ?: return reportFail(app.getString(R.string.client_already_connected))
        // 同一探测端口可以发现多个不同的 TCP 端口，连接其中一台时不要切换 UDP 监听。
        if (!LanDiscover.isEnabled()) LanDiscover.setConnectPort(uri.port)
        Thread({
            try {
                val failed = TsClient.runSession(session, uri, onPaired = {
                    if (saved && retryMs == 0L) {
                        pairingFile(uri.host, uri.port).setLastModified(System.currentTimeMillis())
                    } else if (afterScan && !saved && !uri.pinMode) {
                        runCatching { pairingFile(uri.host, uri.port).writeText(uri.k) }
                            .onFailure { reportFail("已连接，但配对保存失败，下次请重新扫码") }
                    }
                }) {
                    LanSocket.connect(app, uri.host, uri.port, 8000)
                }
                if (failed != null) {
                    reportFail(if (saved) "配对连接失败，请确认电脑已启动或重新扫码" else handshakeFailText(failed))
                }
            } catch (e: Exception) {
                Log.i(TAG, "客户端连接失败: ${e.message}")
                if (session.stopped.count == 0L) return@Thread
                // 首次连不上时等待电脑开机。握手成功后的断线由 TsClient 自己重试。
                if (retryMs > 0 && e is IOException) restorePairing(retryMs)
                else reportFail(connectFailText(e))
            }
        }, "ts-client-${session.address}").start()
    }

    private fun reportFail(msg: String) {
        failures.trySend(msg)
    }

    private fun handshakeFailText(peer: TsPeer?): String {
        return when {
            peer?.handshakeTimedOut() == true ->
                "握手超时：请开飞行模式后再开 Wi‑Fi，或关掉「网络加速 / 智能双通道」"
            peer?.authRejected() == true ->
                "握手失败，请确认 PIN 或密钥"
            peer?.handshakeError()?.contains("EPIPE") == true ->
                "连接被断开，请重试"
            else ->
                "握手失败，请确认 PIN 或密钥"
        }
    }

    private fun connectFailText(e: Exception): String {
        return when (e) {
            is SocketTimeoutException -> "连不上（超时），请确认 IP 和端口"
            is ConnectException -> "连不上，请确认电脑已启动且同一网段"
            is UnknownHostException -> "IP 无效"
            else -> "连接失败: ${e.message ?: e.javaClass.simpleName}"
        }
    }
}
