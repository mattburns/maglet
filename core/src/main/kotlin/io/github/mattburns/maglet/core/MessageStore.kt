package io.github.mattburns.maglet.core

import java.io.File
import java.util.TreeSet

/**
 * The shared history: the newest [capacity] messages, newest first.
 * Optionally mirrored to a directory, one JSON file per message.
 */
class MessageStore(private val dir: File? = null, val capacity: Int = 500) {
    private val byId = HashMap<String, Message>()
    private val ordered = TreeSet<Message>(compareByDescending<Message> { it.sentAt }.thenBy { it.id })

    /** Reads whatever was saved by an earlier run. Unreadable files are skipped. */
    fun load() {
        val files = dir?.listFiles { f -> f.name.endsWith(".json") } ?: return
        for (f in files) {
            val m = runCatching { MagletJson.decodeFromString(Message.serializer(), f.readText()) }.getOrNull()
            if (m == null || !m.isWellFormed() || "${m.id}.json" != f.name) {
                f.delete()
                continue
            }
            synchronized(this) {
                if (m.id !in byId) {
                    byId[m.id] = m
                    ordered += m
                }
            }
        }
        synchronized(this) { trim() }
    }

    /** True if this message is new here and recent enough to be kept. */
    @Synchronized
    fun wants(ref: MessageRef): Boolean {
        if (ref.id in byId) return false
        return ordered.size < capacity || ref.sentAt > ordered.last().sentAt
    }

    /** Stores a message. Returns false if it was already here or is too old to keep. */
    @Synchronized
    fun add(m: Message): Boolean {
        if (!wants(m.ref)) return false
        byId[m.id] = m
        ordered += m
        dir?.let { d ->
            runCatching {
                d.mkdirs()
                val tmp = File(d, "${m.id}.tmp")
                tmp.writeText(MagletJson.encodeToString(Message.serializer(), m))
                tmp.renameTo(File(d, "${m.id}.json"))
            }
        }
        trim()
        return true
    }

    private fun trim() {
        while (ordered.size > capacity) {
            val old = ordered.pollLast() ?: break
            byId.remove(old.id)
            dir?.let { File(it, "${old.id}.json").delete() }
        }
    }

    @Synchronized fun get(id: String): Message? = byId[id]
    @Synchronized fun contains(id: String): Boolean = id in byId
    @Synchronized fun all(): List<Message> = ordered.toList()
    @Synchronized fun refs(): List<MessageRef> = ordered.map { it.ref }
    val size: Int @Synchronized get() = ordered.size
}
