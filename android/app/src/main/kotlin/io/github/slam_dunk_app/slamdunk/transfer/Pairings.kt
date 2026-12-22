package io.github.slam_dunk_app.slamdunk.transfer

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom

/**
 * The laptops this phone is paired with, their keys, and which recordings each has fetched
 * (docs/phone-transfer.md). Kept in the app's private storage, never in the shared recordings
 * folder: the keys are secrets.
 */
class Pairings(context: Context) {
    data class Laptop(val id: String, val name: String, val key: ByteArray, val pairedAt: Long, val lastSeen: Long?)

    /**
     * A pairing code from the hub's QR code, `https://slam-dunk-app.github.io/pair#v=2&hub=…&name=…&key=…`,
     * or the same as `slamdunk://pair?v=2&…` (docs/phone-transfer.md).
     */
    data class Code(val hub: String, val name: String, val key: ByteArray)

    private val file = File(context.filesDir, "pairings.json")
    private val laptops = LinkedHashMap<String, Laptop>()
    /** Laptop id → the recordings (folder names) it has fetched and checked. */
    private val received = HashMap<String, MutableSet<String>>()

    /** A laptop removed here: its old key, to tell it so when it calls (behaviour.md, "Unpairing"). */
    private class Removed(val key: ByteArray, val at: Long)
    private val removed = HashMap<String, Removed>()

    /** This phone's id, as the hub knows it: random, made once. */
    val phoneId: String

    init {
        val json = runCatching { JSONObject(file.readText()) }.getOrNull()
        phoneId = json?.optString("phone")?.takeIf { it.isNotEmpty() } ?: hex(16)
        json?.optJSONArray("laptops")?.let { a ->
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val l = Laptop(
                    o.getString("id"), o.getString("name"), decodeKey(o.getString("key")),
                    o.getLong("pairedAt"), if (o.has("lastSeen")) o.getLong("lastSeen") else null,
                )
                laptops[l.id] = l
                val r = o.optJSONArray("received") ?: JSONArray()
                received[l.id] = (0 until r.length()).mapTo(HashSet()) { r.getString(it) }
            }
        }
        json?.optJSONArray("removed")?.let { a ->
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                removed[o.getString("id")] = Removed(decodeKey(o.getString("key")), o.getLong("at"))
            }
        }
        if (json == null) save()
    }

    @Synchronized fun all(): List<Laptop> = laptops.values.toList()

    @Synchronized fun get(id: String): Laptop? = laptops[id]

    /**
     * Pairs, or replaces the key of a laptop paired before (it showed a new code). Not seen with
     * the new key yet: paired once the laptop reaches the phone with it.
     */
    @Synchronized fun add(code: Code, now: Long) {
        val old = laptops[code.hub]
        laptops[code.hub] = Laptop(code.hub, code.name, code.key, old?.pairedAt ?: now, null)
        received.getOrPut(code.hub) { HashSet() }
        removed.remove(code.hub)
        save()
    }

    /**
     * Forgets a laptop. Removed here ([tell]), its key is kept a while to tell the laptop when it
     * calls; unpaired by the laptop itself, there's nobody to tell.
     */
    @Synchronized fun remove(id: String, tell: Boolean, now: Long) {
        val l = laptops.remove(id) ?: return
        received.remove(id)
        if (tell) removed[id] = Removed(l.key, now)
        save()
    }

    /** The old key of a laptop removed here, while it is kept. */
    @Synchronized fun removedKey(id: String, now: Long): ByteArray? {
        val r = removed[id] ?: return null
        if (now - r.at <= KEEP_REMOVED_MS) return r.key
        removed.remove(id)
        save()
        return null
    }

    @Synchronized fun seen(id: String, name: String?, now: Long) {
        val l = laptops[id] ?: return
        laptops[id] = l.copy(name = name?.takeIf { it.isNotBlank() } ?: l.name, lastSeen = now)
        // Saved at most once a minute: the hub calls every few seconds.
        if (l.lastSeen == null || now - l.lastSeen > 60_000 || l.name != laptops[id]?.name) save()
    }

    @Synchronized fun markReceived(id: String, recording: String) {
        if (id !in laptops) return
        if (received.getOrPut(id) { HashSet() }.add(recording)) save()
    }

    @Synchronized fun hasReceived(id: String, recording: String): Boolean = received[id]?.contains(recording) == true

    /** The laptops that have the recording, oldest pairing first. */
    @Synchronized fun receivedBy(recording: String): List<String> =
        laptops.keys.filter { received[it]?.contains(recording) == true }

    private fun save() {
        val json = JSONObject().put("phone", phoneId).put(
            "laptops",
            JSONArray(
                laptops.values.map { l ->
                    JSONObject()
                        .put("id", l.id).put("name", l.name).put("key", encodeKey(l.key))
                        .put("pairedAt", l.pairedAt).apply { l.lastSeen?.let { put("lastSeen", it) } }
                        .put("received", JSONArray(received[l.id].orEmpty().sorted()))
                },
            ),
        ).put(
            "removed",
            JSONArray(removed.map { (id, r) -> JSONObject().put("id", id).put("key", encodeKey(r.key)).put("at", r.at) }),
        )
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json.toString())
        tmp.renameTo(file)
    }

    companion object {
        const val PROTOCOL = 2

        /** How long a removed laptop's key is kept to tell it so. */
        const val KEEP_REMOVED_MS = 30L * 24 * 3600 * 1000

        /** The pairing link: opens the app where it's installed, its download page where not. */
        const val LINK = "https://slam-dunk-app.github.io/pair#"
        private const val SCHEME = "slamdunk://pair?"

        /** The code a QR code or a link holds, or null if it's another kind of code. */
        fun parse(text: String): Code? {
            val fields = when {
                text.startsWith(LINK) -> text.substring(LINK.length)
                text.startsWith(SCHEME) -> text.substring(SCHEME.length)
                else -> return null
            }
            val uri = runCatching { Uri.parse(SCHEME + fields) }.getOrNull() ?: return null
            if (uri.getQueryParameter("v") != PROTOCOL.toString()) return null
            val hub = uri.getQueryParameter("hub")?.takeIf { it.matches(Regex("[0-9a-f]{16}")) } ?: return null
            val name = uri.getQueryParameter("name")?.takeIf { it.isNotBlank() }?.take(64) ?: return null
            val key = uri.getQueryParameter("key")?.let { runCatching { decodeKey(it) }.getOrNull() } ?: return null
            if (key.size != 32) return null
            return Code(hub, name, key)
        }

        fun decodeKey(text: String): ByteArray = Base64.decode(text, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

        fun encodeKey(key: ByteArray): String = Base64.encodeToString(key, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

        private fun hex(bytes: Int): String =
            ByteArray(bytes).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    }
}
