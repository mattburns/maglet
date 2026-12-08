package io.github.mattburns.maglet

import io.github.mattburns.maglet.core.Drawing
import io.github.mattburns.maglet.core.Identity
import io.github.mattburns.maglet.core.Message

/** The things Android makes us ask for once, each explained on the parchment first. */
enum class SetupStep { CHIME, AWAKE }

/** What the slate needs from the world beyond its own wood and parchment. */
interface SlateHost {
    val identity: Identity?
    fun keepName(name: Drawing)
    fun peers(): List<Identity>
    /** Every message on the network, newest first. */
    fun history(): List<Message>
    fun send(to: Identity, drawing: Drawing)
    /** Drawings for this slate that have not been revealed yet, oldest first. */
    fun unseen(): List<Message>
    fun markSeen(id: String)
    fun nextSetupStep(): SetupStep?
    fun beginSetupStep(step: SetupStep)
}
