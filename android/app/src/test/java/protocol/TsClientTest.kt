package protocol

import cn.rmshadows.textsend.FileQueue
import cn.rmshadows.textsend.FileTransfer
import cn.rmshadows.textsend.KeepAlive
import cn.rmshadows.textsend.LanDiscover
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.SocketAddress
import java.nio.ByteBuffer
import java.net.ConnectException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class TsClientTest {
    private val servers = mutableListOf<TsPeer>()

    @After
    fun closeConnections() {
        TsClient.state.value.connecting?.let(TsClient::disconnect)
        TsClient.state.value.sessions.forEach(TsClient::disconnect)
        servers.forEach(TsPeer::close)
        FileTransfer.unassigned.clearPending()
    }

    @Test
    fun cancelledAttemptCannotReplaceOrRemoveRetry() {
        val old = TsClient.begin("::1", 54300)!!
        assertTrue(TsClient.state.value.connected.isEmpty())
        TsClient.disconnect(old)
        val retry = TsClient.begin("::1", 54300)!!
        assertEquals("[::1]:54300", retry.address)
        assertFalse(TsClient.ready(old))
        assertFalse(TsClient.finish(old))
        assertSame(retry, TsClient.state.value.connecting)
        assertTrue(TsClient.finish(retry))
        assertFalse(KeepAlive.clientActive)
    }

    @Test
    fun filesAreQueuedOnlyForTheChosenSession() {
        val a = TsClient.Session("a:1")
        val b = TsClient.Session("b:2")
        val own = FileQueue.Item("1", "a.txt", 5, null, null, "folder", "a.txt")
        val share = FileQueue.Item("2", "share.txt", 7, null, null)
        assertTrue(a.files.add(own))
        assertTrue(FileTransfer.unassigned.add(own.copy(id = "duplicate")))
        a.files.takeSharedFiles()
        assertEquals(0, FileTransfer.unassigned.pendingCount())
        assertTrue(FileTransfer.unassigned.add(share))
        b.files.takeSharedFiles()
        a.files.takeSharedFiles()
        assertEquals(listOf(own), a.files.snapshot())
        assertEquals(listOf(share), b.files.snapshot())
        assertEquals(0, FileTransfer.unassigned.pendingCount())
    }

    @Test
    fun twoServersExchangeMessagesAndDisconnectIndependently() = runBlocking {
        val a = connect()
        val b = connect()
        assertEquals(listOf(a.session, b.session), TsClient.state.value.connected)
        assertNull(TsClient.begin("127.0.0.1", a.port))
        val failed = TsClient.begin("192.0.2.1", 54300)!!
        assertTrue(TsClient.finish(failed))
        assertTrue(KeepAlive.clientActive)

        a.server.sendText("from A")
        b.server.sendText("from B")
        withTimeout(5000) {
            assertEquals("from B", b.session.messages.first())
            assertEquals("from A", a.session.messages.first())
        }
        TsClient.find(a.session.address)!!.peer!!.sendText("to A")
        assertEquals("to A", a.received.poll(5, TimeUnit.SECONDS))
        assertTrue(b.received.isEmpty())

        a.server.close()
        withTimeout(5000) { TsClient.state.first { it.connected == listOf(b.session) } }
        assertTrue(KeepAlive.clientActive)
        TsClient.find(b.session.address)!!.peer!!.sendText("to B")
        assertEquals("to B", b.received.poll(5, TimeUnit.SECONDS))
        TsClient.disconnect(b.session)
        assertFalse(TsClient.state.value.active)
        assertFalse(KeepAlive.clientActive)
    }

    @Test
    fun scannedSessionsReconnectIndependentlyAndRetainPendingFiles() = runBlocking {
        val host = "127.0.0.1"
        val addr = InetAddress.getByName(host)
        ServerSocket(0, 1, addr).use { a ->
            ServerSocket(0, 1, addr).use { b ->
                val first = scanned(a)
                val second = scanned(b)
                val oldPeer = first.session.peer
                val pending = FileQueue.Item("1", "first.txt", 4, null, null)
                first.session.files.add(pending)
                first.server.close()
                withTimeout(5000) { TsClient.state.first { first.session in it.reconnecting } }
                assertSame(first.session, TsClient.find(first.session.address))
                assertTrue(KeepAlive.shouldRun)
                assertNull(TsClient.begin(host, a.localPort, scanned = true))
                second.server.sendText("still online")
                withTimeout(5000) { assertEquals("still online", second.session.messages.first()) }

                val resumed = accept(a, first.material)
                withTimeout(5000) { TsClient.state.first { it.connected == listOf(first.session, second.session) } }
                assertNotSame(oldPeer, first.session.peer)
                assertEquals(listOf(pending), first.session.files.snapshot())
                resumed.sendText("back")
                withTimeout(5000) { assertEquals("back", first.session.messages.first()) }

                TsClient.disconnect(second.session)
                second.worker.join(2000)
                assertFalse(second.worker.isAlive)
                resumed.close()
                withTimeout(5000) { TsClient.state.first { first.session in it.reconnecting } }
                assertTrue(KeepAlive.shouldRun)
                TsClient.disconnect(first.session)
                first.worker.join(2000)
                assertFalse(first.worker.isAlive)
                assertFalse(TsClient.state.value.active)
                assertFalse(KeepAlive.shouldRun)
                assertEquals(3, first.attempts.get())
                assertEquals(1, second.attempts.get())
            }
        }
    }

    @Test
    fun discoveryContinuesWhileConnectedAndRefreshesAfterDisconnect() = runBlocking {
        val link = connect()
        var time = 0L
        val cycle = LanDiscover.DiscoveryCycle { time }
        DiscoverySocket().use { socket ->
            fun discover(port: Int, name: String): List<String> {
                time += 1000
                socket.reply(port, name)
                val previous = socket.probes
                val peers = cycle.poll(socket, 54300)
                assertTrue(socket.probes > previous)
                return peers.map { it.name }
            }

            assertTrue(link.session.peer!!.isAlive)
            assertEquals(listOf("A"), discover(54300, "A"))
            assertEquals(listOf("A", "B"), discover(54301, "B"))
            assertEquals(listOf("A", "B2"), discover(54301, "B2"))
            TsClient.disconnect(link.session)
            assertEquals(listOf("B2"), discover(54301, "B2"))
            assertEquals(listOf("A2", "B2"), discover(54300, "A2"))
        }
    }

    // 只在内存中模拟探测包和服务端广播，测试不会向实际局域网发包。
    private class DiscoverySocket : DatagramSocket(null as SocketAddress?) {
        var probes = 0
        private lateinit var response: ByteArray

        fun reply(port: Int, name: String) {
            val bytes = name.toByteArray()
            response = ByteBuffer.allocate(16 + bytes.size)
                .put("TSD1".toByteArray()).put(1).putShort(port.toShort())
                .put(bytes.size.toByte()).put(bytes).putLong(port.toLong()).array()
        }

        override fun send(packet: DatagramPacket) {
            assertEquals(54300, packet.port)
            assertEquals("TSQ1", String(packet.data, 0, 4))
            probes++
        }

        override fun receive(packet: DatagramPacket) {
            response.copyInto(packet.data)
            packet.length = response.size
            packet.address = InetAddress.getByName("192.0.2.50")
        }
    }

    @Test
    fun unreachableFirstScanDoesNotStartAnEndlessRetry() {
        val uri = TsUri.parse(PairingMaterial.generate().toPskUri("127.0.0.1", 54300))
        val session = TsClient.begin(uri.host, uri.port, scanned = true)!!
        assertThrows(ConnectException::class.java) {
            TsClient.runSession(session, uri) { throw ConnectException() }
        }
        assertFalse(TsClient.state.value.active)
        assertFalse(KeepAlive.shouldRun)
    }

    private data class Scanned(
        val session: TsClient.Session,
        val material: PairingMaterial,
        val server: TsPeer,
        val worker: Thread,
        val attempts: AtomicInteger
    )

    private suspend fun scanned(listener: ServerSocket): Scanned {
        val material = PairingMaterial.generate()
        val uri = TsUri.parse(material.toPskUri("127.0.0.1", listener.localPort))
        val session = TsClient.begin(uri.host, uri.port, scanned = true)!!
        val attempts = AtomicInteger()
        val worker = thread(isDaemon = true) {
            TsClient.runSession(session, uri) {
                // 第一次重连时局域网仍未恢复。
                if (attempts.incrementAndGet() == 2) throw ConnectException()
                Socket(uri.host, uri.port)
            }
        }
        val server = accept(listener, material)
        withTimeout(5000) { TsClient.state.first { session in it.connected } }
        return Scanned(session, material, server, worker, attempts)
    }

    private fun accept(listener: ServerSocket, material: PairingMaterial): TsPeer {
        listener.soTimeout = 8000
        val server = TsPeer(listener.accept(), material, null, null, null, null)
        servers.add(server)
        thread(isDaemon = true) { server.run() }
        return server
    }

    private data class Link(
        val session: TsClient.Session,
        val port: Int,
        val server: TsPeer,
        val received: LinkedBlockingQueue<String>
    )

    private suspend fun connect(): Link {
        val host = "127.0.0.1"
        val material = PairingMaterial.generate()
        ServerSocket(0, 1, InetAddress.getByName(host)).use { listener ->
            val port = listener.localPort
            val session = TsClient.begin(host, port)!!
            val socket = Socket(host, port)
            val received = LinkedBlockingQueue<String>()
            val server = TsPeer(listener.accept(), material, null, null, null) { received.add(it) }
            servers.add(server)
            val client = TsPeer(socket, TsUri.parse(material.toPinUri(host, port)), null,
                { TsClient.ready(session) }, null, session::receive)
            assertTrue(TsClient.attach(session, client))
            thread(isDaemon = true) { server.run() }
            thread(isDaemon = true) {
                client.run()
                TsClient.finish(session)
            }
            withTimeout(5000) { TsClient.state.first { session in it.connected } }
            return Link(session, port, server, received)
        }
    }
}
