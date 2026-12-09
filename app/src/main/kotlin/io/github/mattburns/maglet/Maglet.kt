package io.github.mattburns.maglet

import android.content.Context
import android.os.Handler
import android.os.Looper
import io.github.mattburns.maglet.core.Drawing
import io.github.mattburns.maglet.core.Identity
import io.github.mattburns.maglet.core.MagletJson
import io.github.mattburns.maglet.core.Message
import io.github.mattburns.maglet.core.MessageStore
import io.github.mattburns.maglet.core.Node
import io.github.mattburns.maglet.core.TcpTransport
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Everything the slate knows, shared by the screen and the background
 * service: who we are, the public history, who is nearby, and which drawings
 * addressed to us have not been revealed yet.
 */
class Maglet(private val app: Context) : Node.Listener {

    interface Watcher {
        fun onPeersChanged() {}
        fun onHistoryChanged() {}
        /** A drawing addressed to this slate arrived while the slate was on screen. */
        fun onArrived(message: Message) {}
    }

    private val main = Handler(Looper.getMainLooper())
    private val prefs = app.getSharedPreferences("maglet", Context.MODE_PRIVATE)
    private val identityFile = File(app.filesDir, "identity.json")
    private val watchers = CopyOnWriteArraySet<Watcher>()

    val io: ExecutorService = Executors.newCachedThreadPool { r -> Thread(r, "maglet-io").apply { isDaemon = true } }
    val store = MessageStore(File(app.filesDir, "messages"))

    @Volatile var identity: Identity? = loadIdentity()
        private set

    /** The port our server listens on; 0 while the service is not running. */
    @Volatile var listenPort: Int = 0

    val node = Node(
        identity = { identity },
        store = store,
        transport = TcpTransport(),
        listenPort = { listenPort },
        background = { work -> io.execute(work) },
    ).also { it.listener = this }

    /** True while the slate is on screen, when it chimes for itself instead of posting a notification. */
    @Volatile var onScreen: Boolean = false
        set(value) {
            field = value
            screenWatcher?.invoke()
        }

    /** Told whenever [onScreen] changes; the service listens hard on screen and lightly off it. */
    @Volatile var screenWatcher: (() -> Unit)? = null

    private val unseen = ArrayList<String>(prefs.getString("unseen", "")!!.split(',').filter { it.isNotEmpty() })

    init {
        io.execute {
            store.load()
            main.post { watchers.forEach { it.onHistoryChanged() } }
        }
    }

    fun watch(w: Watcher) { watchers += w }
    fun unwatch(w: Watcher) { watchers -= w }

    // ---- identity --------------------------------------------------------

    private fun loadIdentity(): Identity? = runCatching {
        MagletJson.decodeFromString(Identity.serializer(), identityFile.readText())
    }.getOrNull()

    /** Keeps the handwritten name. The device's id is made once and never changes. */
    fun keepName(name: Drawing) {
        val me = Identity(identity?.id ?: UUID.randomUUID().toString(), name)
        identityFile.writeText(MagletJson.encodeToString(Identity.serializer(), me))
        identity = me
    }

    // ---- messages --------------------------------------------------------

    fun peers(): List<Identity> = node.peers().map { it.identity }

    fun send(to: Identity, drawing: Drawing) {
        io.execute { node.send(to, drawing) }
    }

    /** Drawings for us that have not been revealed yet, oldest first. */
    fun unseen(): List<Message> = synchronized(unseen) { unseen.toList() }.mapNotNull { store.get(it) }

    fun markSeen(id: String) {
        synchronized(unseen) {
            unseen.remove(id)
            saveUnseen()
        }
        Notifier.cancelMessage(app, id)
    }

    private fun saveUnseen() = prefs.edit().putString("unseen", unseen.joinToString(",")).apply()

    // ---- one-time setup steps --------------------------------------------

    fun wasAsked(step: String) = prefs.getBoolean("asked_$step", false)
    fun setAsked(step: String) = prefs.edit().putBoolean("asked_$step", true).apply()

    // ---- from the network (background threads) ----------------------------

    override fun onPeersChanged() {
        main.post { watchers.forEach { it.onPeersChanged() } }
    }

    override fun onMessageStored(message: Message) {
        val me = identity
        val forMe = me != null && message.to.id == me.id && message.from.id != me.id
        if (forMe) {
            synchronized(unseen) {
                unseen += message.id
                saveUnseen()
            }
            if (onScreen) Chime.play(app) else Notifier.announce(app, message)
        }
        main.post {
            watchers.forEach { it.onHistoryChanged() }
            if (forMe) watchers.forEach { it.onArrived(message) }
        }
    }

    companion object {
        fun of(context: Context): Maglet = (context.applicationContext as MagletApp).maglet
    }
}
