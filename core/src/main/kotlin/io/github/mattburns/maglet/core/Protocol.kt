package io.github.mattburns.maglet.core

import kotlinx.serialization.Serializable
import java.io.IOException

/**
 * The whole conversation between two slates. Each exchange is one request and
 * one response. It knows nothing about how peers are found or how bytes move:
 * that is [Transport]'s business.
 *
 *  - hello: who are you?            -> identity (null until a name is written)
 *  - refs:  what do you hold?       -> id + time of every message
 *  - get:   give me message [id]    -> message
 *  - put:   here is a [message]     -> ok
 *
 * Every request also says who is asking and where they listen, so a slate that
 * is contacted by a stranger can call back even if its own discovery missed them.
 */
@Serializable
data class Request(
    val op: String,
    val senderId: String? = null,
    val senderPort: Int = 0,
    val id: String? = null,
    val message: Message? = null,
) {
    companion object {
        const val HELLO = "hello"
        const val REFS = "refs"
        const val GET = "get"
        const val PUT = "put"
    }
}

@Serializable
data class Response(
    val ok: Boolean = true,
    val identity: Identity? = null,
    val refs: List<MessageRef>? = null,
    val message: Message? = null,
)

data class PeerAddress(val host: String, val port: Int)

fun interface Transport {
    @Throws(IOException::class)
    fun exchange(to: PeerAddress, request: Request): Response
}
