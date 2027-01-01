package io.github.sarefo.blepageturner

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet

object TurnerState {
    enum class BlePhase {
        STOPPED,
        ADVERTISING,
        CONNECTED,
        READY,
        ERROR,
    }

    enum class KeyPreset(
        val id: Int,
        val label: String,
        val nextUsage: Byte,
        val prevUsage: Byte,
    ) {
        LEFT_RIGHT(0, "Left / Right Arrows (CrossPlay / BOOX)", BleHidPeripheral.KEY_RIGHT_ARROW, BleHidPeripheral.KEY_LEFT_ARROW),
        PAGE_UP_DOWN(1, "Page Up / Page Down (PDF / Desktop)", BleHidPeripheral.KEY_PAGE_DOWN, BleHidPeripheral.KEY_PAGE_UP),
        UP_DOWN(2, "Up / Down Arrows (Vertical Scroll)", BleHidPeripheral.KEY_DOWN_ARROW, BleHidPeripheral.KEY_UP_ARROW);

        companion object {
            fun fromId(id: Int): KeyPreset = entries.firstOrNull { it.id == id } ?: LEFT_RIGHT
        }
    }

    data class Snapshot(
        val running: Boolean = false,
        val phase: BlePhase = BlePhase.STOPPED,
        val statusText: String = "Stopped",
        val peerInfo: String = "",
        val advertisedName: String = "",
        val lastEvents: List<String> = emptyList(),
    )

    private const val PREFS = "turner_prefs"
    private const val KEY_SWAP_VOLUME = "swap_volume"
    private const val KEY_HAPTIC = "haptic"
    private const val KEY_PRESET = "key_preset"
    private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<(Snapshot) -> Unit>()
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Volatile
    var snapshot: Snapshot = Snapshot()
        private set

    fun addListener(listener: (Snapshot) -> Unit) {
        listeners.add(listener)
        mainHandler.post { listener(snapshot) }
    }

    fun removeListener(listener: (Snapshot) -> Unit) {
        listeners.remove(listener)
    }

    fun update(transform: (Snapshot) -> Snapshot) {
        val next = transform(snapshot)
        snapshot = next
        mainHandler.post {
            for (l in listeners) l(next)
        }
    }

    fun log(msg: String) {
        val line = "${timeFmt.format(Date())}  $msg"
        update { s ->
            val list = (listOf(line) + s.lastEvents).take(12)
            s.copy(lastEvents = list)
        }
    }

    fun isSwapVolume(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_SWAP_VOLUME, false)

    fun setSwapVolume(ctx: Context, swap: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_SWAP_VOLUME, swap).apply()
    }

    fun isHapticEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_HAPTIC, true)

    fun setHapticEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_HAPTIC, enabled).apply()
    }

    fun keyPreset(ctx: Context): KeyPreset =
        KeyPreset.fromId(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_PRESET, KeyPreset.LEFT_RIGHT.id))

    fun setKeyPreset(ctx: Context, preset: KeyPreset) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_PRESET, preset.id).apply()
    }

    fun isKeepScreenOn(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_KEEP_SCREEN_ON, true)

    fun setKeepScreenOn(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_KEEP_SCREEN_ON, enabled).apply()
    }
}
