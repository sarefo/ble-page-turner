package io.github.sarefo.blepageturner

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.service.quicksettings.TileService
import android.util.Log

class PageTurnerService : Service() {
    companion object {
        private const val TAG = "PageTurnerService"
        private const val CHANNEL_ID = "ble_turner_channel"
        private const val NOTIF_ID = 1042

        const val ACTION_START = "io.github.sarefo.blepageturner.START"
        const val ACTION_STOP = "io.github.sarefo.blepageturner.STOP"
        const val ACTION_NEXT_PAGE = "io.github.sarefo.blepageturner.NEXT_PAGE"
        const val ACTION_PREV_PAGE = "io.github.sarefo.blepageturner.PREV_PAGE"

        private const val VOLUME_DEBOUNCE_MS = 180L

        fun start(context: Context) {
            val intent = Intent(context, PageTurnerService::class.java).setAction(ACTION_START)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PageTurnerService::class.java))
        }

        fun sendManualTurn(context: Context, next: Boolean) {
            val intent = Intent(context, PageTurnerService::class.java)
                .setAction(if (next) ACTION_NEXT_PAGE else ACTION_PREV_PAGE)
            context.startService(intent)
        }
    }

    private var started = false
    private var mediaSession: MediaSession? = null
    private var silentTrack: AudioTrack? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var pairingReceiver: BroadcastReceiver? = null
    private var screenOffReceiver: BroadcastReceiver? = null
    private var lastVolumeEventMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                shutdownResources()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_NEXT_PAGE -> {
                triggerPageTurn(next = true, source = "Button")
                return START_STICKY
            }
            ACTION_PREV_PAGE -> {
                triggerPageTurn(next = false, source = "Button")
                return START_STICKY
            }
            else -> {
                ensureRunning()
                return START_STICKY
            }
        }
    }

    private fun ensureRunning() {
        if (started) return
        started = true

        createNotificationChannel()
        val notif = buildNotification("Starting BLE HID…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BlePageTurner:BleHid").apply {
            setReferenceCounted(false)
            acquire()
        }

        setupVolumeCapture()
        registerPairingReceiver()
        registerScreenOffReceiver()

        TurnerState.update {
            it.copy(
                running = true,
                phase = TurnerState.BlePhase.ADVERTISING,
                statusText = "Starting BLE HID…",
                advertisedName = BleHidPeripheral.advertisedName(this),
            )
        }
        requestTileRefresh()

        val ok = BleHidPeripheral.activate(this) { phase, statusText, peerInfo ->
            if (!started) return@activate
            if (phase == TurnerState.BlePhase.READY) {
                refreshMediaSessionActive()
            }
            TurnerState.update {
                it.copy(
                    running = phase != TurnerState.BlePhase.STOPPED,
                    phase = phase,
                    statusText = statusText,
                    peerInfo = peerInfo,
                    advertisedName = BleHidPeripheral.advertisedName(this),
                )
            }
            updateNotification(statusText)
            requestTileRefresh()
        }

        if (!ok) {
            shutdownResources()
            stopSelf()
        }
    }

    private fun setupVolumeCapture() {
        val session = MediaSession(this, "BlePageTurner")
        session.setCallback(object : MediaSession.Callback() {}, Handler(Looper.getMainLooper()))

        val volumeProvider = object : VolumeProvider(VOLUME_CONTROL_RELATIVE, 100, 50) {
            override fun onAdjustVolume(direction: Int) {
                Log.i(TAG, "onAdjustVolume(direction=$direction)")
                currentVolume = 50
                if (direction == 0) return
                val now = SystemClock.elapsedRealtime()
                if (now - lastVolumeEventMs < VOLUME_DEBOUNCE_MS) return
                lastVolumeEventMs = now

                val swap = TurnerState.isSwapVolume(this@PageTurnerService)
                val isVolDown = direction < 0
                val nextPage = if (swap) !isVolDown else isVolDown
                val src = if (isVolDown) "Vol Down" else "Vol Up"
                triggerPageTurn(next = nextPage, source = src)
            }

            override fun onSetVolumeTo(volume: Int) {
                Log.i(TAG, "onSetVolumeTo(volume=$volume)")
                currentVolume = 50
            }
        }

        session.setPlaybackToRemote(volumeProvider)
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "BLE Page Turner")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "Volume buttons turn pages")
                .build(),
        )
        session.setPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, 0L, 1.0f)
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE)
                .build(),
        )
        session.isActive = true
        mediaSession = session

        try {
            val sampleRate = 8000
            val silentBytes = ByteArray(sampleRate * 2 / 4) // 250 ms of 16-bit mono silence
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(silentBytes.size)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(silentBytes, 0, silentBytes.size)
            track.play()
            silentTrack = track
        } catch (e: Exception) {
            Log.w(TAG, "Silent audio primer failed (continuing with MediaSession)", e)
        }
    }

    private fun refreshMediaSessionActive() {
        val session = mediaSession ?: return
        try {
            session.setPlaybackState(
                PlaybackState.Builder()
                    .setState(PlaybackState.STATE_PLAYING, 0L, 1.0f)
                    .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE)
                    .build(),
            )
            session.isActive = true
        } catch (e: Exception) {
            Log.w(TAG, "refreshMediaSessionActive failed", e)
        }
    }

    private fun registerScreenOffReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF && started) {
                    refreshMediaSessionActive()
                }
            }
        }
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(receiver, filter)
        }
        screenOffReceiver = receiver
    }

    private fun registerPairingReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != BluetoothDevice.ACTION_PAIRING_REQUEST) return
                val variant = intent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, -1)
                Log.i(TAG, "Pairing request received (variant=$variant)")
                TurnerState.log("Pairing prompt — tap Pair (older firmware: PIN 123456)")
            }
        }
        val filter = IntentFilter(BluetoothDevice.ACTION_PAIRING_REQUEST)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, RECEIVER_EXPORTED)
        } else {
            registerReceiver(receiver, filter)
        }
        pairingReceiver = receiver
    }

    private fun triggerPageTurn(next: Boolean, source: String) {
        val preset = TurnerState.keyPreset(this)
        val usage = if (next) preset.nextUsage else preset.prevUsage
        val dirLabel = if (next) "Next Page" else "Prev Page"
        val sent = BleHidPeripheral.sendKeyTap(usage, dirLabel)
        if (sent) {
            TurnerState.log("$source → $dirLabel")
            if (TurnerState.isHapticEnabled(this)) {
                buzz(next)
            }
        } else {
            TurnerState.log("$source ignored (reader not connected)")
        }
    }

    private fun buzz(next: Boolean) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            val effect = if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                vibrator.areAllPrimitivesSupported(
                    VibrationEffect.Composition.PRIMITIVE_CLICK,
                    VibrationEffect.Composition.PRIMITIVE_TICK,
                )
            ) {
                if (next) {
                    VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.9f)
                        .compose()
                } else {
                    VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.6f)
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.6f, 55)
                        .compose()
                }
            } else if (next) {
                VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
            } else {
                VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
            }
            vibrator.vibrate(effect)
        } catch (_: Exception) {
        }
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(CHANNEL_ID, "BLE Page Turner", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Keeps BLE page turner and screen-off volume buttons active"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(statusText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, PageTurnerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_turner)
            .setContentTitle("BLE Page Turner")
            .setContentText(statusText)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(null, "Stop", stopIntent).build())
            .build()
    }

    private fun updateNotification(statusText: String) {
        if (!started) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(statusText))
    }

    private fun requestTileRefresh() {
        try {
            TileService.requestListeningState(this, ComponentName(this, TurnerTileService::class.java))
        } catch (_: Exception) {
        }
    }

    private fun shutdownResources() {
        if (!started) return
        started = false

        pairingReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: Exception) {
            }
        }
        pairingReceiver = null

        screenOffReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: Exception) {
            }
        }
        screenOffReceiver = null

        try {
            silentTrack?.stop()
            silentTrack?.release()
        } catch (_: Exception) {
        }
        silentTrack = null

        try {
            mediaSession?.setPlaybackState(
                PlaybackState.Builder().setState(PlaybackState.STATE_STOPPED, 0L, 0f).build(),
            )
            mediaSession?.isActive = false
            mediaSession?.release()
        } catch (_: Exception) {
        }
        mediaSession = null

        BleHidPeripheral.deactivate()

        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        wakeLock = null

        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
            getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
        } catch (_: Exception) {
        }

        TurnerState.update {
            it.copy(
                running = false,
                phase = TurnerState.BlePhase.STOPPED,
                statusText = "Stopped",
                peerInfo = "",
            )
        }
        requestTileRefresh()
    }

    override fun onDestroy() {
        shutdownResources()
        super.onDestroy()
    }
}
