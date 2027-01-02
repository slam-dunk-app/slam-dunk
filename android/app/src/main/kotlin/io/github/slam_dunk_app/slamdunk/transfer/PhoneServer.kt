package io.github.slam_dunk_app.slamdunk.transfer

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The phone's side of docs/phone-transfer.md: a small HTTP server the hub connects to, on the
 * phone's hotspot. Every request but hello is signed with the laptop's pairing key, and every
 * answer proves the phone knows it too.
 *
 * Recordings are folders under [root]; [recordings] lists the complete ones.
 */
class PhoneServer(
    private val pairings: Pairings,
    private val phoneName: String,
    private val root: () -> File,
    private val recordings: () -> List<Listed>,
    private val listener: Listener,
) {
    /** A complete recording: its folder name, when it started (Unix ms). */
    data class Listed(val id: String, val startedAt: Long)

    interface Listener {
        /** A paired laptop made a signed request. */
        fun onContact(laptop: String)

        /** A laptop fetched part of a recording: [fraction] of it is over (0–1). */
        fun onProgress(laptop: String, recording: String, fraction: Double)

        /** A laptop has the recording, checked. */
        fun onReceived(laptop: String, recording: String)

        /**
         * A laptop shows the calibration board: the side of its squares, [measured] or only
         * guessed from a typical screen.
         */
        fun onBoard(squareMm: Double, measured: Boolean)

        /** A laptop unpaired itself. */
        fun onUnpaired(laptop: String)
    }

    /** While recording, nothing is sent: reading files mustn't compete with writing them. */
    @Volatile var recording = false
        set(on) {
            if (field == on) return
            field = on
            changed()
        }

    /** The user is calibrating the camera: laptops show the board for it meanwhile. */
    @Volatile var calibrating = false
        set(on) {
            if (field == on) return
            field = on
            boardFrom.set(null)
            changed()
        }

    /** The laptop whose board counts in this calibration: the first to show one. */
    private val boardFrom = AtomicReference<String?>(null)

    /** Counts changes a waiting laptop should hear about at once (see /v1/wait). */
    private val changes = ReentrantLock()
    private val changeSignal = changes.newCondition()
    private var version = 0L

    /** Something changed (a recording or calibration started or stopped, a laptop was removed): wake waiters. */
    fun changed() = changes.withLock {
        version++
        changeSignal.signalAll()
    }

    private var socket: ServerSocket? = null
    // A few workers and a short queue: more connections than that are closed at once, so nobody on
    // the hotspot can pile them up. The hub makes one request at a time.
    private val connections = ThreadPoolExecutor(
        WORKERS, WORKERS, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(QUEUED),
        { Thread(it, "phone-server") },
    )
    private val nonces = LinkedHashMap<String, Long>()
    private val sha256Cache = ConcurrentHashMap<String, String>()
    /** Per laptop and recording: the total size, and how far each file has been fetched. */
    private val progress = ConcurrentHashMap<String, Progress>()

    private class Progress(val total: Long) {
        val fetched = ConcurrentHashMap<String, Long>()
        @Volatile var reportedAt = 0L
    }

    /**
     * The system refused the app a socket (EPERM, EACCES): its network access is off. Laptops
     * can't reach the phone until it's allowed again.
     */
    @Volatile var refused = false
        private set

    @Synchronized
    fun start() {
        if (socket != null) return
        val s = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(java.net.InetSocketAddress(PORT))
            }
        } catch (e: IOException) {
            Log.w(TAG, "can't listen on $PORT: $e")
            refused = deniedBySystem(e)
            return
        }
        refused = false
        socket = s
        Thread({ accept(s) }, "phone-server-accept").start()
        Log.i(TAG, "listening on $PORT")
    }

    private fun deniedBySystem(e: Throwable): Boolean {
        var t: Throwable? = e
        while (t != null) {
            val errno = (t as? android.system.ErrnoException)?.errno
            if (errno == android.system.OsConstants.EPERM || errno == android.system.OsConstants.EACCES) return true
            // Socket creation reports it only in the message: "socket failed: EPERM (...)".
            if (t.message?.let { "EPERM" in it || "EACCES" in it } == true) return true
            t = t.cause
        }
        return false
    }

    @Synchronized
    fun stop() {
        socket?.close()
        socket = null
    }

    val running: Boolean get() = socket != null

    private fun accept(s: ServerSocket) {
        while (!s.isClosed) {
            val c = try {
                s.accept()
            } catch (e: SocketException) {
                break
            }
            try {
                connections.execute { c.use(::handle) }
            } catch (e: RejectedExecutionException) {
                runCatching { c.close() }
            }
        }
    }

    // -- HTTP ------------------------------------------------------------------------------------

    private class Request(val method: String, val target: String, val headers: Map<String, String>, val body: ByteArray) {
        val path: String = target.substringBefore('?')
        fun header(name: String) = headers[name.lowercase()]
    }

    private fun handle(c: Socket) {
        // The request has to arrive quickly and whole; answering may take longer.
        c.soTimeout = REQUEST_MS.toInt()
        val input = BufferedInputStream(c.getInputStream())
        val out = c.getOutputStream()
        val request = try {
            read(input, System.nanoTime() + REQUEST_MS * 1_000_000) ?: return
        } catch (e: IOException) {
            return
        }
        c.soTimeout = 30_000
        try {
            route(request, out)
        } catch (e: IOException) {
            // The laptop went away mid-answer; it continues where it stopped.
        } catch (e: Exception) {
            Log.w(TAG, "${request.method} ${request.path}: $e")
            runCatching { json(out, 500, JSONObject().put("error", "Something went wrong on the phone."), null, null) }
        }
    }

    private fun read(input: InputStream, deadline: Long): Request? {
        val line = readLine(input, deadline) ?: return null
        val parts = line.split(" ")
        if (parts.size < 3) return null
        val headers = HashMap<String, String>()
        while (true) {
            val h = readLine(input, deadline) ?: return null
            if (h.isEmpty()) break
            if (headers.size >= MAX_HEADERS) return null
            val i = h.indexOf(':')
            if (i > 0) headers[h.substring(0, i).trim().lowercase()] = h.substring(i + 1).trim()
        }
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        if (length !in 0..MAX_BODY) return null
        val body = ByteArray(length)
        var got = 0
        while (got < length) {
            if (System.nanoTime() > deadline) return null
            val n = input.read(body, got, length - got)
            if (n < 0) return null
            got += n
        }
        return Request(parts[0], parts[1], headers, body)
    }

    private fun readLine(input: InputStream, deadline: Long): String? {
        val sb = StringBuilder()
        while (true) {
            if (System.nanoTime() > deadline) return null
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length > 8192) return null
            sb.append(b.toChar())
        }
    }

    // -- routing ---------------------------------------------------------------------------------

    private fun route(r: Request, out: OutputStream) {
        if (r.method == "GET" && r.path == "/v1/hello") {
            val hello = JSONObject()
                .put("app", "SLAM Dunk")
                .put("protocol", Pairings.PROTOCOL)
                .put("phone", JSONObject().put("id", pairings.phoneId).put("name", phoneName))
            return json(out, 200, hello, null, null)
        }
        val laptop = when (val auth = authenticate(r)) {
            is Auth.Refused -> return json(out, 401, JSONObject().put("error", auth.reason), null, null)
            // Removed here: say so, signed with the old key, so the laptop can believe it.
            is Auth.Removed -> return json(out, 410, JSONObject().put("error", "This phone removed the laptop."), auth.key, r.header("X-SlamDunk-Nonce"))
            is Auth.Laptop -> auth.laptop
        }
        val key = laptop.key
        val nonce = r.header("X-SlamDunk-Nonce")!!
        fun answer(status: Int, body: JSONObject) = json(out, status, body, key, nonce)
        listener.onContact(laptop.id)

        if (r.method == "GET" && r.path == "/v1/wait") {
            // Answered when something changes, or after a while: so the laptop hears at once.
            val ms = (r.target.substringAfter("s=", "").substringBefore('&').toDoubleOrNull() ?: 0.0)
                .coerceIn(0.0, MAX_WAIT_S) * 1000
            val changed = changes.withLock {
                val since = version
                var left = (ms * 1_000_000).toLong()
                while (version == since && left > 0) left = changeSignal.awaitNanos(left)
                version != since
            }
            // Removed (or paired again with a new key) meanwhile.
            val now = pairings.get(laptop.id)
            if (now == null || !now.key.contentEquals(key)) {
                return if (now == null && pairings.removedKey(laptop.id, System.currentTimeMillis())?.contentEquals(key) == true) {
                    answer(410, JSONObject().put("error", "This phone removed the laptop."))
                } else {
                    json(out, 401, JSONObject().put("error", "This laptop isn't paired with the phone."), null, null)
                }
            }
            return answer(200, JSONObject().put("changed", changed))
        }

        if (r.method == "POST" && r.path == "/v1/connect") {
            val body = runCatching { JSONObject(String(r.body)) }.getOrNull()
            pairings.seen(laptop.id, body?.optString("hub_name"), System.currentTimeMillis())
            // Only while calibrating: before, the size goes nowhere.
            var takesBoard = false
            val board = body?.optJSONObject("board")
            val mm = board?.optDouble("square_mm") ?: Double.NaN
            if (calibrating && board != null && mm.isFinite() && mm > 0) {
                boardFrom.compareAndSet(null, laptop.id)
                takesBoard = boardFrom.get() == laptop.id
                if (takesBoard) listener.onBoard(mm, board.optBoolean("measured"))
            }
            return answer(
                200,
                JSONObject()
                    .put("phone", JSONObject().put("id", pairings.phoneId).put("name", phoneName))
                    .put("calibrating", calibrating)
                    .put("takes_board", takesBoard),
            )
        }
        if (r.method == "DELETE" && r.path == "/v1/pairing") {
            answer(200, JSONObject())
            pairings.remove(laptop.id, tell = false, now = System.currentTimeMillis())
            listener.onUnpaired(laptop.id)
            return
        }
        if (recording) return answer(503, JSONObject().put("error", "The phone is recording. It sends once the recording stops."))
        if (r.method == "GET" && r.path == "/v1/recordings") {
            val list = JSONArray()
            for (rec in recordings()) {
                val dir = File(root(), rec.id)
                list.put(
                    JSONObject()
                        .put("id", rec.id).put("name", rec.id).put("created", rec.startedAt / 1000.0)
                        .put("size", files(dir).sumOf { it.second.length() })
                        .put("received", pairings.hasReceived(laptop.id, rec.id)),
                )
            }
            return answer(200, JSONObject().put("recordings", list))
        }
        val m = Regex("^/v1/recordings/([^/]+)/(files|sha256|received)(?:/(.+))?$").find(r.path)
            ?: return answer(404, JSONObject().put("error", "Not found."))
        val id = decode(m.groupValues[1])
        val kind = m.groupValues[2]
        val rel = m.groupValues[3].takeIf { it.isNotEmpty() }?.let(::decode)
        val dir = File(root(), id)
        if (recordings().none { it.id == id } || !dir.isDirectory) return answer(404, JSONObject().put("error", "No such recording."))

        when {
            kind == "received" && r.method == "POST" -> {
                pairings.markReceived(laptop.id, id)
                progress.remove("${laptop.id}/$id")
                listener.onReceived(laptop.id, id)
                answer(200, JSONObject())
            }
            kind == "files" && rel == null && r.method == "GET" -> {
                val list = files(dir)
                progress["${laptop.id}/$id"] = Progress(list.sumOf { it.second.length() }.coerceAtLeast(1))
                answer(200, JSONObject().put("files", JSONArray(list.map { (path, f) -> JSONObject().put("path", path).put("size", f.length()) })))
            }
            rel != null && r.method == "GET" -> {
                val f = inside(dir, rel) ?: return answer(404, JSONObject().put("error", "No such file."))
                if (kind == "sha256") {
                    answer(200, JSONObject().put("sha256", sha256(f)))
                } else {
                    file(out, r, f, laptop.id, key, nonce) { offset -> fetched(laptop.id, id, rel, offset) }
                }
            }
            else -> answer(404, JSONObject().put("error", "Not found."))
        }
    }

    private fun fetched(laptop: String, recording: String, path: String, offset: Long) {
        val p = progress["$laptop/$recording"] ?: return
        p.fetched[path] = offset
        val now = System.currentTimeMillis()
        if (now - p.reportedAt < 250) return
        p.reportedAt = now
        listener.onProgress(laptop, recording, (p.fetched.values.sum().toDouble() / p.total).coerceIn(0.0, 1.0))
    }

    // -- signing ---------------------------------------------------------------------------------

    private sealed interface Auth {
        class Laptop(val laptop: Pairings.Laptop) : Auth
        class Refused(val reason: String) : Auth
        class Removed(val key: ByteArray) : Auth
    }

    private fun authenticate(r: Request): Auth {
        val hub = r.header("X-SlamDunk-Hub").orEmpty()
        val ts = r.header("X-SlamDunk-Time").orEmpty()
        val nonce = r.header("X-SlamDunk-Nonce").orEmpty()
        val mac = r.header("X-SlamDunk-Auth").orEmpty()
        val now = System.currentTimeMillis()
        val laptop = pairings.get(hub)
        val key = laptop?.key ?: pairings.removedKey(hub, now) ?: return Auth.Refused("This laptop isn't paired with the phone.")
        val expected = hmac(key, listOf(r.method, r.target, hub, ts, nonce, hex(sha256(r.body))).joinToString("\n"))
        if (!MessageDigest.isEqual(expected.toByteArray(), mac.toByteArray())) return Auth.Refused("Wrong key: scan the hub's code again.")
        val time = ts.toLongOrNull()
        if (time == null || kotlin.math.abs(now / 1000 - time) > 300) {
            return Auth.Refused("The phone's and the laptop's clocks differ by more than 5 minutes.")
        }
        synchronized(nonces) {
            nonces.entries.removeAll { now - it.value > 600_000 }
            if (nonce.length < 16 || nonce in nonces) return Auth.Refused("Replayed request.")
            nonces[nonce] = now
        }
        return if (laptop != null) Auth.Laptop(laptop) else Auth.Removed(key)
    }

    private fun proof(key: ByteArray, nonce: String, status: Int, body: ByteArray?): String =
        hmac(key, listOf("phone", nonce, status.toString(), body?.let { hex(sha256(it)) } ?: "file").joinToString("\n"))

    // -- answers ---------------------------------------------------------------------------------

    private fun json(out: OutputStream, status: Int, data: JSONObject, key: ByteArray?, nonce: String?) {
        val body = data.toString().toByteArray()
        val head = StringBuilder("HTTP/1.1 $status ${reason(status)}\r\n")
            .append("Content-Type: application/json\r\n")
            .append("Content-Length: ${body.size}\r\n")
            .append("Connection: close\r\n")
        if (key != null && nonce != null) head.append("X-SlamDunk-Proof: ${proof(key, nonce, status, body)}\r\n")
        out.write(head.append("\r\n").toString().toByteArray())
        out.write(body)
        out.flush()
    }

    private fun file(out: OutputStream, r: Request, f: File, laptop: String, key: ByteArray, nonce: String, onFetched: (Long) -> Unit) {
        val size = f.length()
        val start = Regex("^bytes=(\\d+)-$").find(r.header("Range").orEmpty())?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        if (start > 0 && start >= size) return json(out, 416, JSONObject().put("error", "Range not satisfiable."), key, nonce)
        val status = if (start > 0) 206 else 200
        val head = StringBuilder("HTTP/1.1 $status ${reason(status)}\r\n")
            .append("Content-Type: application/octet-stream\r\n")
            .append("Content-Length: ${size - start}\r\n")
            .append("Connection: close\r\n")
            .append("X-SlamDunk-Proof: ${proof(key, nonce, status, null)}\r\n")
        if (start > 0) head.append("Content-Range: bytes $start-${size - 1}/$size\r\n")
        out.write(head.append("\r\n").toString().toByteArray())
        RandomAccessFile(f, "r").use { raf ->
            raf.seek(start)
            val buf = ByteArray(256 * 1024)
            var at = start
            while (at < size) {
                // Starting a recording pauses sending at once (behaviour.md, "Laptops").
                if (recording) throw IOException("recording started")
                // Removed (or paired again with a new key) meanwhile: not a byte more.
                if (pairings.get(laptop)?.key?.contentEquals(key) != true) throw IOException("unpaired")
                val n = raf.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                at += n
                onFetched(at)
            }
        }
        out.flush()
    }

    // -- files -----------------------------------------------------------------------------------

    /** Every file of a recording, with its path in it, in a fixed order. */
    private fun files(dir: File): List<Pair<String, File>> =
        dir.walkTopDown().filter { it.isFile }.map { it.relativeTo(dir).invariantSeparatorsPath to it }.sortedBy { it.first }.toList()

    /** The file at [rel] in [dir]; null for paths that leave it. */
    private fun inside(dir: File, rel: String): File? {
        val f = File(dir, rel).canonicalFile
        return f.takeIf { it.isFile && it.path.startsWith(dir.canonicalPath + File.separator) }
    }

    private fun sha256(f: File): String {
        val cacheKey = "${f.path}:${f.length()}:${f.lastModified()}"
        sha256Cache[cacheKey]?.let { return it }
        val digest = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return hex(digest.digest()).also { sha256Cache[cacheKey] = it }
    }

    private companion object {
        const val TAG = "PhoneServer"
        const val PORT = 47800
        const val MAX_BODY = 1 shl 16
        const val MAX_HEADERS = 64
        // One each for a few laptops waiting (/v1/wait) and their requests.
        const val WORKERS = 6
        const val QUEUED = 4

        /** The longest a laptop may wait for a change, in seconds. */
        const val MAX_WAIT_S = 5.0

        /** How long a request may take to arrive. */
        const val REQUEST_MS = 10_000L

        fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

        fun hmac(key: ByteArray, msg: String): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            return hex(mac.doFinal(msg.toByteArray()))
        }

        fun decode(s: String): String = URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")

        fun reason(status: Int) = when (status) {
            200 -> "OK"
            206 -> "Partial Content"
            401 -> "Unauthorized"
            404 -> "Not Found"
            410 -> "Gone"
            416 -> "Range Not Satisfiable"
            503 -> "Service Unavailable"
            else -> "Error"
        }
    }
}
