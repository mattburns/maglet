package io.github.mattburns.maglet.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncTest {
    @Test fun `two slates that were apart reconcile their history when they meet`() {
        val net = FakeNet()
        val mildred = net.Slate("mildred")
        val maud = net.Slate("maud")

        // Each makes messages while the other is unreachable.
        val m1 = mildred.at(100).draw(maud)
        val m2 = mildred.at(300).draw(maud)
        val m3 = maud.at(200).draw(mildred)
        assertEquals(setOf(m1.id, m2.id), mildred.ids())
        assertEquals(setOf(m3.id), maud.ids())

        // Only Mildred discovers Maud. That alone must be enough.
        assertTrue(mildred.node.contact(maud.address))

        val everything = setOf(m1.id, m2.id, m3.id)
        assertEquals(everything, mildred.ids())
        assertEquals(everything, maud.ids())
        assertEquals(listOf(m2.id, m3.id, m1.id), maud.store.all().map { it.id })
        assertEquals(mildred.store.all(), maud.store.all())

        // Each knows the other by their handwritten name.
        assertEquals(listOf(maud.identity), mildred.node.peers().map { it.identity })
        assertEquals(listOf(mildred.identity), maud.node.peers().map { it.identity })

        // Meeting again moves nothing.
        val storedBefore = mildred.arrived.size + maud.arrived.size
        mildred.node.contact(maud.address); maud.node.contact(mildred.address)
        assertEquals(storedBefore, mildred.arrived.size + maud.arrived.size)
    }

    @Test fun `a message goes to everyone, tagged with who it is from and to`() {
        val net = FakeNet()
        val mildred = net.Slate("mildred"); val maud = net.Slate("maud"); val enid = net.Slate("enid")
        mildred.node.contact(maud.address); mildred.node.contact(enid.address); maud.node.contact(enid.address)

        val m = mildred.draw(maud)

        for (slate in listOf(mildred, maud, enid)) {
            val held = slate.store.get(m.id)
            assertNotNull("${slate.name} should hold it", held)
            assertEquals(mildred.identity, held!!.from)
            assertEquals(maud.identity, held.to)
        }
        // Enid, who it was not for, still has it in her history, but can tell it is not hers.
        assertEquals(listOf(m), enid.arrived)
        assertFalse(enid.arrived.single().to.id == enid.identity.id)
        assertTrue(maud.arrived.single().to.id == maud.identity.id)
    }

    @Test fun `a slate that was asleep catches up, including through a third slate`() {
        val net = FakeNet()
        val mildred = net.Slate("mildred"); val maud = net.Slate("maud"); val enid = net.Slate("enid")
        mildred.node.contact(maud.address); mildred.node.contact(enid.address); maud.node.contact(enid.address)

        net.unplugged += maud.address
        val missed = mildred.draw(maud)
        assertNull(maud.store.get(missed.id))
        assertNotNull(enid.store.get(missed.id))

        // Mildred goes away entirely; Maud wakes and hears it from Enid instead.
        net.unplugged.clear(); net.unplugged += mildred.address
        maud.node.refresh()
        assertEquals(missed, maud.store.get(missed.id))
        assertEquals(listOf(missed), maud.arrived)
    }

    @Test fun `a peer that stops answering is forgotten after two failed checks`() {
        val net = FakeNet()
        val mildred = net.Slate("mildred"); val maud = net.Slate("maud")
        mildred.node.contact(maud.address)
        net.unplugged += maud.address

        mildred.node.refresh()
        assertEquals(1, mildred.node.peers().size)
        mildred.node.refresh()
        assertTrue(mildred.node.peers().isEmpty())

        net.unplugged.clear()
        mildred.node.contact(maud.address)
        assertEquals(1, mildred.node.peers().size)
    }

    @Test fun `a peer reported lost is dropped at once if it does not answer`() {
        val net = FakeNet()
        val mildred = net.Slate("mildred"); val maud = net.Slate("maud")
        mildred.node.contact(maud.address)
        mildred.node.verify(maud.address)
        assertEquals(1, mildred.node.peers().size)
        net.unplugged += maud.address
        mildred.node.verify(maud.address)
        assertTrue(mildred.node.peers().isEmpty())
    }

    @Test fun `a slate never lists itself`() {
        val net = FakeNet()
        val mildred = net.Slate("mildred")
        assertFalse(mildred.node.contact(mildred.address))
        assertTrue(mildred.node.peers().isEmpty())
    }

    @Test fun `sending an empty slate does nothing`() {
        val net = FakeNet()
        val mildred = net.Slate("mildred"); val maud = net.Slate("maud")
        mildred.node.contact(maud.address)
        assertNull(mildred.node.send(maud.identity, Drawing()))
        assertEquals(0, mildred.store.size + maud.store.size)
    }

    @Test fun `junk offered by a stranger is refused`() {
        val net = FakeNet()
        val mildred = net.Slate("mildred"); val maud = net.Slate("maud")
        val bad = Message("../escape", maud.identity, mildred.identity, 5, squiggle())
        assertFalse(mildred.node.handle(Request(Request.PUT, message = bad), "x").ok)
        assertFalse(mildred.node.handle(Request("dance"), "x").ok)
        assertEquals(0, mildred.store.size)
    }

    @Test fun `full slates do not shuttle old messages back and forth`() {
        val net = FakeNet()
        val mildred = net.Slate("mildred", capacity = 5); val maud = net.Slate("maud", capacity = 5)
        (1..8L).forEach { mildred.at(it * 10).draw(maud) }       // Mildred keeps 40..80
        (1..8L).forEach { maud.at(it * 10 + 5).draw(mildred) }    // Maud keeps 45..85
        mildred.node.contact(maud.address)

        // Both settle on the same newest five.
        assertEquals(listOf(85L, 80L, 75L, 70L, 65L), mildred.store.all().map { it.sentAt })
        assertEquals(mildred.ids(), maud.ids())

        // A further meeting costs only the greeting and the comparison of ids, in each direction.
        net.exchanges = 0
        mildred.node.contact(maud.address)
        assertEquals(2, net.exchanges)
    }
}
