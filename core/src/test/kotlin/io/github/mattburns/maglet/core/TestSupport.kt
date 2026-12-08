package io.github.mattburns.maglet.core

import java.io.IOException
import java.util.UUID

fun squiggle(seed: Int = 1, points: Int = 12): Drawing {
    val b = StrokeBuilder()
    for (i in 0 until points) b.add(0.1f + i * 0.05f, 0.2f + ((i * seed) % 5) * 0.1f, (i % 10) / 10f, i * 8)
    return Drawing(listOf(b.build()))
}

fun person(label: Int) = Identity(UUID.randomUUID().toString(), squiggle(label))

/** An in-process network: slates are wired straight to each other, through real JSON. */
class FakeNet {
    private val nodes = HashMap<PeerAddress, Node>()
    val unplugged = HashSet<PeerAddress>()
    var exchanges = 0

    inner class Slate(val name: String, capacity: Int = 500) : Node.Listener {
        val identity = person(name.hashCode())
        val address = PeerAddress(name, 4000 + nodes.size)
        val store = MessageStore(capacity = capacity)
        val arrived = ArrayList<Message>()
        var peerChanges = 0
        private var now = 1_000L
        val node = Node(
            identity = { identity },
            store = store,
            transport = { to, request ->
                exchanges++
                if (to in unplugged || address in unplugged) throw IOException("unreachable")
                val target = nodes[to] ?: throw IOException("nobody at $to")
                val wire = MagletJson.encodeToString(Request.serializer(), request)
                val answer = target.handle(MagletJson.decodeFromString(Request.serializer(), wire), address.host)
                MagletJson.decodeFromString(Response.serializer(), MagletJson.encodeToString(Response.serializer(), answer))
            },
            listenPort = { address.port },
            clock = { now },
        ).also { it.listener = this; nodes[address] = it }

        fun at(time: Long) = apply { now = time }
        fun draw(to: Slate, seed: Int = 3) = node.send(to.identity, squiggle(seed))!!
        fun ids() = store.all().map { it.id }.toSet()

        override fun onPeersChanged() { peerChanges++ }
        override fun onMessageStored(message: Message) { arrived += message }
    }
}
