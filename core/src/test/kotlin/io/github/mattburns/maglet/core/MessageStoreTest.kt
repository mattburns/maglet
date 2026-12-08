package io.github.mattburns.maglet.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

class MessageStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val a = person(1)
    private val b = person(2)
    private fun msg(at: Long) = Message(UUID.randomUUID().toString(), a, b, at, squiggle())

    @Test fun `newest first, and no duplicates`() {
        val store = MessageStore()
        val m1 = msg(10); val m3 = msg(30); val m2 = msg(20)
        assertTrue(store.add(m1)); assertTrue(store.add(m3)); assertTrue(store.add(m2))
        assertFalse(store.add(m2))
        assertEquals(listOf(m3, m2, m1), store.all())
    }

    @Test fun `keeps only the most recent 500`() {
        val store = MessageStore()
        val all = (1..520L).map { msg(it) }
        all.shuffled().forEach { store.add(it) }
        assertEquals(500, store.size)
        assertEquals(520L, store.all().first().sentAt)
        assertEquals(21L, store.all().last().sentAt)
        assertNull(store.get(all[0].id))
        // Something older than everything held is refused rather than churned through.
        assertFalse(store.wants(MessageRef(UUID.randomUUID().toString(), 5)))
        assertFalse(store.add(msg(5)))
        assertTrue(store.wants(MessageRef(UUID.randomUUID().toString(), 9999)))
    }

    @Test fun `history survives a restart`() {
        val dir = tmp.newFolder("messages")
        val first = MessageStore(dir, capacity = 3)
        val msgs = (1..5L).map { msg(it) }
        msgs.forEach { first.add(it) }
        assertEquals(3, dir.listFiles()!!.size)

        File(dir, "rubbish.json").writeText("{not json")
        val second = MessageStore(dir, capacity = 3).apply { load() }
        assertEquals(listOf(msgs[4], msgs[3], msgs[2]), second.all())
        assertFalse(File(dir, "rubbish.json").exists())
    }
}
