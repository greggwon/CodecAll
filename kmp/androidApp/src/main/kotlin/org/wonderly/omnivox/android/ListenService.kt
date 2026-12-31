package org.wonderly.omnivox.android

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.wonderly.omnivox.AppState
import org.wonderly.omnivox.HardwarePtt
import org.wonderly.omnivox.Session

/**
 * Keeps Omnivox listening (and a radio's PTT button working) while its
 * screen is closed or off: a foreground service, with a notification
 * naming the channel and who's talking, from Connect until Disconnect.
 *
 * MainActivity starts it when a channel connects (and again on each return
 * to the screen, so it gains the microphone once that's allowed); it stops
 * itself when the session ends.
 */
class ListenService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching = false

    /** Network radios' PTT broadcasts: these arrive with the screen off too. */
    private val pttReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action ?: return
            when (action) {
                in PTT_DOWN -> HardwarePtt.broadcast(action, true)
                in PTT_UP -> HardwarePtt.broadcast(action, false)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Listening", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while Omnivox is connected to a channel"
                setShowBadge(false)
            }
        )
        val filter = IntentFilter().apply { (PTT_DOWN + PTT_UP).forEach(::addAction) }
        ContextCompat.registerReceiver(this, pttReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val state = Model.state
        if (intent?.action == ACTION_DISCONNECT) {
            state?.disconnect()
            stop()
            return START_NOT_STICKY
        }
        val session = state?.session
        if (session == null || !session.isActive) {
            stop()
            return START_NOT_STICKY
        }
        // The microphone only if it's allowed: a microphone service without
        // the permission is refused.
        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
            (if (mic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        ServiceCompat.startForeground(this, NOTE_ID, notification(session), types)
        CarService.start(this)
        if (!watching) {
            watching = true
            watch(state)
        }
        return START_NOT_STICKY
    }

    /**
     * Follows the session: the notification's text, and stopping when it
     * ends. Polled, not snapshotFlow: the session changes on the network
     * threads, and Compose only reports those writes while it draws, so
     * with the screen off the notification (and the car) went stale.
     */
    private fun watch(state: AppState) {
        scope.launch {
            var last: Any? = Unit
            while (isActive) {
                val s = state.session
                val v = if (s == null || !s.isActive) null else s to (s.talker?.let { it.callsign ?: it.who } to s.statusText)
                if (v != last) {
                    last = v
                    if (v == null) {
                        stop()
                        return@launch
                    }
                    getSystemService(NotificationManager::class.java).notify(NOTE_ID, notification(v.first))
                }
                delay(250)
            }
        }
    }

    private fun notification(s: Session): Notification = notification(this, s)

    private fun stop() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        CarService.stop(this)
        HardwarePtt.release()
        unregisterReceiver(pttReceiver)
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "listening"
        const val NOTE_ID = 1

        /** The "Listening" notification; CarService shares it (the same ID). */
        fun notification(ctx: Context, s: Session): Notification {
            val open = PendingIntent.getActivity(
                ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val disconnect = PendingIntent.getService(
                ctx, 1, Intent(ctx, ListenService::class.java).setAction(ACTION_DISCONNECT),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val c = s.channel
            val talker = s.talker
            return NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_omnivox)
                .setContentTitle(c.title.ifBlank { c.name })
                .setContentText(talker?.let { "${it.callsign ?: it.who} talking" } ?: s.statusText)
                .setContentIntent(open)
                .addAction(0, "Disconnect", disconnect)
                .setOngoing(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .build()
        }

        private const val ACTION_DISCONNECT = "org.wonderly.omnivox.DISCONNECT"

        /**
         * The PTT broadcasts radio makers use. The UNIWA F400 sends
         * com.ptt1/com.ptt2 to every app (the others, from its firmware's
         * list, go to particular PoC apps or to other makers' radios); one
         * press brings several, and the repeats change nothing.
         */
        val PTT_DOWN = setOf(
            "com.ptt1.action.PTT.down",
            "com.ptt2.action.PTT.down",
            "android.intent.action.PTT.down",
            "android.intent.action.ptt.down",
            "com.android.action.PTT_DOWN",
            "com.zello.ptt.down",
            "com.ecom.intent.action.PTT_BUTTON_DOWN",
            "com.samsung.android.knox.intent.action.PTT_PRESS",
            "com.sonim.intent.action.PTT_KEY_DOWN",
        )
        val PTT_UP = setOf(
            "com.ptt1.action.PTT.up",
            "com.ptt2.action.PTT.up",
            "android.intent.action.PTT.up",
            "android.intent.action.ptt.up",
            "com.android.action.PTT_UP",
            "com.zello.ptt.up",
            "com.ecom.intent.action.PTT_BUTTON_UP",
            "com.samsung.android.knox.intent.action.PTT_RELEASE",
            "com.sonim.intent.action.PTT_KEY_UP",
        )

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, ListenService::class.java))
        }
    }
}

/** The app's model, for the whole process: the screen comes and goes, the connection stays. */
object Model {
    val state: AppState? get() = org.wonderly.omnivox.AppModel.peek()

    fun get(): AppState = org.wonderly.omnivox.AppModel.get()
}
