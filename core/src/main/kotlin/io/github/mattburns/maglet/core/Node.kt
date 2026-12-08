package io.github.mattburns.maglet.core

import java.io.IOException
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * One slate's part in the network: it answers other slates' requests, keeps
 * track of who is around, broadcasts new messages to everyone, and reconciles
 * history with each peer it meets so that every slate ends up holding
 * everything. Discovery is someone else's job: tell the node an address with
 * [contact] and it does the rest.
 */
class Node(
    private val identity: () -> Identity?,
    val store: MessageStore,
    private val transport: Transport,
    private val listenPort: () -> Int,
    /** Runs follow-up work (calling back a stranger, broadcasting). Tests run it inline. */
    private val background: (() -> Unit) -> Unit = { it() },
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    interface Listener {
        fun onPeersChanged() {}
        /** A message this slate had not seen before has been stored (sent here, relayed, or caught up). */
        fun onMessageStored(message: Message) {}
    }

    data class Peer(val identity: Identity, val address: PeerAddress)

    @Volatile var listener: Listener? = null

    private val peers = ConcurrentHashMap<String, Peer>()
    private val strikes = ConcurrentHashMap<String, Int>()
    private val contacting: MutableSet<PeerAddress> = Collections.synchronizedSet(HashSet())

    fun peers(): List<Peer> = peers.values.sortedBy { it.identity.id }

    // ---- answering -------------------------------------------------------

    fun handle(request: Request, remoteHost: String): Response {
        val response = when (request.op) {
            Request.HELLO -> Response(identity = identity())
            Request.REFS -> Response(refs = store.refs())
            Request.GET -> request.id?.let { store.get(it) }.let { Response(ok = it != null, message = it) }
            Request.PUT -> Response(ok = request.message?.let { accept(it) } ?: false)
            else -> Response(ok = false)
        }
        noticeSender(request, remoteHost)
        return response
    }

    /** If whoever just spoke to us is not someone we know at that address, go and meet them. */
    private fun noticeSender(request: Request, remoteHost: String) {
        val id = request.senderId ?: return
        if (request.senderPort !in 1..65535 || id == identity()?.id) return
        val address = PeerAddress(remoteHost, request.senderPort)
        if (peers[id]?.address == address || address in contacting) return
        background { runCatching { contact(address) } }
    }

    private fun accept(message: Message): Boolean {
        if (!message.isWellFormed()) return false
        if (store.add(message)) listener?.onMessageStored(message)
        return true
    }

    // ---- calling ---------------------------------------------------------

    private fun ask(to: PeerAddress, op: String, id: String? = null, message: Message? = null): Response =
        transport.exchange(to, Request(op, identity()?.id, listenPort(), id, message))

    /**
     * Greets the slate at [address], remembers it as a peer and reconciles
     * history with it. Returns false if it turned out to be ourselves, has no
     * name yet, or we have no name yet. Throws if it cannot be reached.
     */
    @Throws(IOException::class)
    fun contact(address: PeerAddress): Boolean {
        val me = identity() ?: return false
        if (!contacting.add(address)) return false
        try {
            val them = ask(address, Request.HELLO).identity ?: return false
            if (them.id == me.id || !isUuid(them.id)) return false
            val before = peers.put(them.id, Peer(them, address))
            strikes.remove(them.id)
            if (before?.identity != them) listener?.onPeersChanged()
            reconcile(address)
            return true
        } finally {
            contacting.remove(address)
        }
    }

    /** Fetches what they have and we lack, then gives them what we have and they lack. */
    @Throws(IOException::class)
    fun reconcile(address: PeerAddress) {
        val theirs = ask(address, Request.REFS).refs ?: return
        for (ref in theirs.sortedBy { it.sentAt }) {
            if (!store.wants(ref)) continue
            ask(address, Request.GET, id = ref.id).message?.let { if (it.id == ref.id) accept(it) }
        }
        val theirIds = theirs.mapTo(HashSet()) { it.id }
        // If they are full, don't offer things older than their oldest: they would only throw them away.
        val theirFloor = if (theirs.size >= store.capacity) theirs.minOf { it.sentAt } else Long.MIN_VALUE
        for (m in store.all().asReversed()) {
            if (m.id in theirIds || m.sentAt <= theirFloor) continue
            ask(address, Request.PUT, message = m)
        }
    }

    /** Creates, stores and broadcasts a new message. Returns null for an empty drawing or before a name exists. */
    fun send(to: Identity, drawing: Drawing): Message? {
        val me = identity() ?: return null
        if (drawing.isEmpty) return null
        val message = Message(newId(), me, to, clock(), drawing)
        if (!store.add(message)) return null
        listener?.onMessageStored(message)
        // Everyone gets it, not just the addressee: the history is public by design.
        for (peer in peers.values) {
            background { runCatching { ask(peer.address, Request.PUT, message = message) } }
        }
        return message
    }

    /**
     * Re-greets every known peer, catching up on anything missed. A peer that
     * fails [maxStrikes] times in a row is forgotten.
     */
    fun refresh(maxStrikes: Int = 2) {
        for (peer in peers.values.toList()) check(peer, maxStrikes)
    }

    /** Checks one address right now; forgets the peer there if it does not answer. */
    fun verify(address: PeerAddress) {
        peers.values.filter { it.address == address }.forEach { check(it, 1) }
    }

    private fun check(peer: Peer, maxStrikes: Int) {
        try {
            contact(peer.address)
        } catch (e: IOException) {
            val n = (strikes[peer.identity.id] ?: 0) + 1
            if (n >= maxStrikes) {
                strikes.remove(peer.identity.id)
                if (peers.remove(peer.identity.id, peer)) listener?.onPeersChanged()
            } else {
                strikes[peer.identity.id] = n
            }
        }
    }
}
