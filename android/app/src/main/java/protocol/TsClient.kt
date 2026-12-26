package protocol

import cn.rmshadows.textsend.FileQueue
import cn.rmshadows.textsend.KeepAlive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import java.io.IOException
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 进程内保留已握手的连接。每次尝试都有独立身份，旧回调不能移除重连后的会话。 */
object TsClient {
    class Session(val address: String, val scanned: Boolean = false) {
        internal val stopped = CountDownLatch(1)
        internal var candidate: TsPeer? = null
        val files = FileQueue()
        @Volatile var peer: TsPeer? = null
            internal set

        // 原消息页只把最近收到的文本放进剪贴板。未打开时留给本会话下次读取。
        private val inbox = Channel<String>(Channel.CONFLATED)
        val messages = inbox.receiveAsFlow()

        fun receive(text: String) {
            inbox.trySend(text)
        }
    }

    data class State(
        val connecting: Session? = null,
        val sessions: List<Session> = emptyList(),
        val reconnecting: Set<Session> = emptySet()
    ) {
        val connected = sessions.filterNot { it in reconnecting }
        val active get() = connecting != null || sessions.isNotEmpty()
        val hasScanned get() = connecting?.scanned == true || sessions.any { it.scanned }
    }

    private val current = MutableStateFlow(State())
    val state = current.asStateFlow()

    fun find(address: String) = state.value.sessions.firstOrNull { it.address == address }

    @Synchronized
    fun begin(host: String, port: Int, scanned: Boolean = false): Session? {
        val address = if (':' in host) "[${host.lowercase()}]:$port" else "${host.lowercase()}:$port"
        if (current.value.connecting != null || find(address) != null) return null
        val session = Session(address, scanned)
        publish(current.value.copy(connecting = session))
        return session
    }

    @Synchronized
    fun attach(session: Session, peer: TsPeer): Boolean {
        val state = current.value
        if (state.connecting !== session && session !in state.reconnecting) return false
        session.candidate = peer
        return true
    }

    @Synchronized
    fun ready(session: Session): Boolean {
        val old = current.value
        val first = old.connecting === session
        if (!first && session !in old.reconnecting) return false
        session.peer = session.candidate ?: return false
        session.candidate = null
        publish(if (first) old.copy(connecting = null, sessions = old.sessions + session)
                else old.copy(reconnecting = old.reconnecting - session))
        return true
    }

    @Synchronized
    private fun retry(session: Session): Boolean {
        val old = current.value
        if (!session.scanned || session !in old.sessions) return false
        session.peer = null
        session.candidate = null
        publish(old.copy(reconnecting = old.reconnecting + session))
        return true
    }

    /**
     * 每个会话由一个后台线程依次建立连接。只有扫码并成功握手过的会话才重试。
     * 返回握手失败的对端供界面提示。握手成功后才通知调用方保存扫码配对。
     */
    fun runSession(session: Session, uri: TsUri, onPaired: () -> Unit = {}, openSocket: () -> Socket): TsPeer? {
        var waitMs = 1000L
        try {
            if (session.scanned && session.stopped.await(500, TimeUnit.MILLISECONDS)) return null
            while (session.stopped.count != 0L) {
                val started = System.nanoTime()
                try {
                    openSocket().use { socket ->
                        val peer = TsPeer(socket, uri, null, {
                            if (ready(session)) onPaired()
                        }, null, session::receive)
                        if (!attach(session, peer)) return null
                        peer.run()
                        if (session.stopped.count == 0L) return null
                        if (!peer.handshakeSucceeded() &&
                            (current.value.connecting === session || peer.authRejected())) {
                            return peer
                        }
                        if (peer.handshakeSucceeded() &&
                            System.nanoTime() - started >= TimeUnit.SECONDS.toNanos(30)) {
                            waitMs = 1000L
                        }
                    }
                } catch (e: IOException) {
                    if (session.stopped.count == 0L) return null
                    if (current.value.connecting === session) throw e
                }
                if (!retry(session) || session.stopped.await(waitMs, TimeUnit.MILLISECONDS)) return null
                waitMs = (waitMs * 2).coerceAtMost(30000L)
            }
            return null
        } finally {
            finish(session)
        }
    }

    /** 仅当这次尝试还在等待握手时返回 true，供调用方判断是否需要提示失败。 */
    @Synchronized
    fun finish(session: Session): Boolean {
        val old = current.value
        val pending = old.connecting === session
        if (pending) {
            publish(old.copy(connecting = null))
        } else if (session in old.sessions) {
            publish(old.copy(sessions = old.sessions - session, reconnecting = old.reconnecting - session))
        }
        return pending
    }

    fun disconnect(session: Session) {
        val peer = synchronized(this) {
            session.stopped.countDown()
            finish(session)
            session.peer ?: session.candidate
        }
        peer?.close()
    }

    private fun publish(next: State) {
        val old = current.value
        current.value = next
        if (old.active != next.active || old.hasScanned != next.hasScanned) {
            KeepAlive.updateClients(next.active, next.hasScanned)
        }
    }
}
