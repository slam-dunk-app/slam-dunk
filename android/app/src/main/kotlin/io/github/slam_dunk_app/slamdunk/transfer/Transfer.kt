package io.github.slam_dunk_app.slamdunk.transfer

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import io.github.slam_dunk_app.core.Laptop
import io.github.slam_dunk_app.core.Sending
import io.github.slam_dunk_app.core.Text
import io.github.slam_dunk_app.slamdunk.R
import io.github.slam_dunk_app.slamdunk.recording.Storage

/**
 * Sending recordings to paired laptops (behaviour.md, "Laptops"), for the whole process: the
 * server outlives the activity while a laptop is fetching.
 *
 * - While the app is visible, the server answers.
 * - When the app goes to the background during a transfer, [TransferService] keeps the process
 *   going, with a notification, until the transfer is done. Then the server stops.
 * - While recording, the server answers "busy" and stops sending at once.
 *
 * The controller listens on the main thread ([listener]) and turns what happens into events.
 */
@SuppressLint("StaticFieldLeak") // the application context only
object Transfer {
    interface Listener {
        fun onLaptops(laptops: List<Laptop>)
        fun onSending(sending: Sending?)
        fun onReceived(laptop: String, recording: String)

        /** A laptop shows the calibration board, with squares this large (see PhoneServer). */
        fun onBoard(squareMm: Double, measured: Boolean)
    }

    private lateinit var context: Context
    lateinit var pairings: Pairings
        private set
    private lateinit var storage: Storage
    private lateinit var server: PhoneServer
    private val main = Handler(Looper.getMainLooper())

    var listener: Listener? = null
    private var visible = false
    /** Last signed request per laptop (elapsed ms). */
    private val contact = HashMap<String, Long>()
    private var sending: Sending? = null
    private var sendingAt = 0L

    fun init(context: Context) {
        if (::context.isInitialized) return
        this.context = context.applicationContext
        pairings = Pairings(this.context)
        storage = Storage(this.context)
        server = PhoneServer(pairings, phoneName(), { storage.root }, { storage.list().map { PhoneServer.Listed(it.id, it.startedAt) } }, events)
    }

    /** Whether the system refused the phone's server its socket: the app's network access is off. */
    val refused: Boolean get() = server.refused

    /** The activity is visible (resumed) or not. */
    fun visible(on: Boolean) {
        visible = on
        if (on) {
            server.start()
            TransferService.stop(context)
            main.removeCallbacks(check)
            main.post(check)
        } else if (sending != null) {
            // Still visible while pausing: the system allows starting the service now.
            TransferService.start(context)
        }
    }

    /** The activity has stopped: if nothing is being sent, the server stops too. */
    fun hidden() {
        if (sending == null) stopServer()
    }

    var recording: Boolean
        get() = server.recording
        set(on) {
            server.recording = on
            if (on) setSending(null)
        }

    /** Whether the user is calibrating the camera: connected laptops show the board meanwhile. */
    var calibrating: Boolean
        get() = server.calibrating
        set(on) {
            server.calibrating = on
        }

    /** Keeps the laptop's key: paired once the laptop reaches the phone with it. */
    fun pair(code: Pairings.Code) {
        pairings.add(code, System.currentTimeMillis())
        contact.remove(code.hub)
    }

    fun remove(laptop: String) {
        pairings.remove(laptop, tell = true, now = System.currentTimeMillis())
        // A laptop waiting at the phone hears it at once.
        server.changed()
        contact.remove(laptop)
        if (sending?.laptopId == laptop) setSending(null)
        report()
    }

    /** The paired laptops as the app shows them. */
    fun laptops(): List<Laptop> {
        val now = android.os.SystemClock.elapsedRealtime()
        return pairings.all().map { l ->
            Laptop(l.id, l.name, connected = contact[l.id]?.let { now - it < CONNECTED_MS } == true, lastSeen = l.lastSeen)
        }
    }

    private fun stopServer() {
        server.stop()
        TransferService.stop(context)
        main.removeCallbacks(check)
    }

    private val events = object : PhoneServer.Listener {
        override fun onContact(laptop: String) = main.post {
            val first = laptop !in contact || android.os.SystemClock.elapsedRealtime() - contact.getValue(laptop) >= CONNECTED_MS
            contact[laptop] = android.os.SystemClock.elapsedRealtime()
            if (first) report()
        }.let { }

        override fun onProgress(laptop: String, recording: String, fraction: Double) = main.post {
            setSending(Sending(recording, laptop, fraction))
        }.let { }

        override fun onReceived(laptop: String, recording: String) = main.post {
            if (sending?.recordingId == recording) setSending(null)
            listener?.onReceived(laptop, recording)
            if (!visible && sending == null) stopServer()
        }.let { }

        override fun onBoard(squareMm: Double, measured: Boolean) = main.post {
            listener?.onBoard(squareMm, measured)
        }.let { }

        override fun onUnpaired(laptop: String) = main.post {
            contact.remove(laptop)
            report()
        }.let { }
    }

    private fun setSending(s: Sending?) {
        if (s != null) sendingAt = android.os.SystemClock.elapsedRealtime()
        if (s == sending) return
        sending = s
        listener?.onSending(s)
        if (s != null) {
            TransferService.progress(context, pairings.get(s.laptopId)?.name ?: "laptop", s.fraction)
        }
    }

    private fun report() {
        listener?.onLaptops(laptops())
    }

    /** Once a second: connections that went quiet, a transfer that stalled. */
    private val check = object : Runnable {
        override fun run() {
            val now = android.os.SystemClock.elapsedRealtime()
            if (contact.values.any { now - it in CONNECTED_MS until CONNECTED_MS + 1000 }) report()
            if (sending != null && now - sendingAt > STALLED_MS) {
                setSending(null)
                if (!visible) stopServer()
            }
            if (visible || sending != null) main.postDelayed(this, 1000)
        }
    }

    private fun phoneName(): String =
        runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: Build.MODEL

    /** Connected while the hub has called within this long (it calls every 2 s). */
    private const val CONNECTED_MS = 6_000L

    /** A transfer without progress for this long is over (the laptop went away). */
    private const val STALLED_MS = 8_000L
}

/**
 * Keeps the app's process running while a laptop fetches a recording and the app is in the
 * background, with the notification behaviour.md asks for. Stops when the transfer is done.
 */
class TransferService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: lastText
        try {
            startForeground(ID, notification(this, text), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (e: Exception) {
            // The system may not allow it (the app is already in the background): the transfer
            // then pauses, and the laptop continues it when the app is open again.
            Log.w("TransferService", "can't run in the foreground: $e")
            stopSelf()
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "slamdunk:transfer")
                .apply { acquire(30 * 60_000L) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wakeLock?.release()
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        private const val ID = 47800
        private const val CHANNEL = "transfer"
        private const val EXTRA_TEXT = "text"
        @Volatile private var running = false
        @Volatile private var lastText = ""

        fun start(context: Context) {
            running = true
            context.startForegroundService(Intent(context, TransferService::class.java).putExtra(EXTRA_TEXT, lastText))
        }

        fun stop(context: Context) {
            if (!running) return
            running = false
            context.stopService(Intent(context, TransferService::class.java))
        }

        fun progress(context: Context, laptop: String, fraction: Double) {
            lastText = Text.sendingNotification(laptop, fraction)
            // Without the permission (Android 13+), the system still lists the running service.
            val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (running && allowed) context.getSystemService(NotificationManager::class.java).notify(ID, notification(context, lastText))
        }

        private fun notification(context: Context, text: String): Notification {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Sending to laptops", NotificationManager.IMPORTANCE_LOW))
            }
            return Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build()
        }
    }
}
