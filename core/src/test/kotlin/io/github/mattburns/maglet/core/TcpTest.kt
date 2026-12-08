package io.github.mattburns.maglet.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.Socket

/** The same reconciliation as [SyncTest], but over real sockets on this machine. */
class TcpTest {
    private class Real(label: Int) {
        val identity = person(label)
        val store = MessageStore()
        lateinit var server: TcpServer
        val node = Node({ identity }, store, TcpTransport(), { server.port })
        init { server = TcpServer(node::handle).also { it.start() } }
        val address get() = PeerAddress("127.0.0.1", server.port)
    }

    @Test fun `two slates reconcile over TCP`() {
        val a = Real(1); val b = Real(2)
        try {
            val m1 = a.node.send(b.identity, squiggle(4, points = 400))!!
            val m2 = b.node.send(a.identity, squiggle(5))!!
            assertTrue(a.node.contact(b.address))
            assertEquals(setOf(m1.id, m2.id), a.store.all().map { it.id }.toSet())
            assertEquals(a.store.all(), b.store.all())
            assertEquals(listOf(a.identity), b.node.peers().map { it.identity })
        } finally {
            a.server.stop(); b.server.stop()
        }
    }

    @Test fun `rubbish on the socket is dropped and the server carries on`() {
        val a = Real(1); val b = Real(2)
        try {
            Socket("127.0.0.1", a.server.port).use { it.getOutputStream().write("hello witches\n".toByteArray()); it.getInputStream().read() }
            assertTrue(b.node.contact(a.address))
        } finally {
            a.server.stop(); b.server.stop()
        }
    }

    @Test(expected = IOException::class) fun `nobody home is an IOException`() {
        val a = Real(1)
        val port = a.server.port
        a.server.stop()
        TcpTransport().exchange(PeerAddress("127.0.0.1", port), Request(Request.HELLO))
    }
}
