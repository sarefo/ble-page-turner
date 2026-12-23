package io.github.sarefo.blepageturner

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch

class MainActivity : AppCompatActivity() {

    private lateinit var statusTitle: TextView
    private lateinit var statusSub: TextView
    private lateinit var toggleBtn: MaterialButton
    private lateinit var prevBtn: MaterialButton
    private lateinit var nextBtn: MaterialButton
    private lateinit var presetBtn: MaterialButton
    private lateinit var batteryBtn: MaterialButton
    private lateinit var logView: TextView

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val granted = results.values.all { it }
        if (granted) {
            PageTurnerService.start(this)
        } else {
            TurnerState.log("Bluetooth / notification permission denied")
        }
    }

    private val stateListener: (TurnerState.Snapshot) -> Unit = { snap ->
        render(snap)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
    }

    override fun onStart() {
        super.onStart()
        TurnerState.addListener(stateListener)
        updateBatteryButton()
        updatePresetButton()
    }

    override fun onStop() {
        TurnerState.removeListener(stateListener)
        super.onStop()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (TurnerState.snapshot.running &&
            (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP)
        ) {
            if (event?.repeatCount == 0) {
                val swap = TurnerState.isSwapVolume(this)
                val isVolDown = keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
                val nextPage = if (swap) !isVolDown else isVolDown
                PageTurnerService.sendManualTurn(this, next = nextPage)
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (TurnerState.snapshot.running &&
            (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP)
        ) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun buildUi(): ScrollView {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(48), dp(20), dp(28))
        }

        val header = TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
        }
        root.addView(header)

        val subtitle = TextView(this).apply {
            text = "Turns your phone's volume buttons into a BLE HID page turner — even with the screen off."
            textSize = 14f
            alpha = 0.78f
            setPadding(0, dp(6), 0, dp(18))
        }
        root.addView(subtitle)

        // Status card
        val card = MaterialCardView(this).apply {
            radius = dp(16).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1)
        }
        val cardBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        statusTitle = TextView(this).apply {
            text = "Stopped"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
        }
        statusSub = TextView(this).apply {
            text = "Tap Start, then pair from your e-reader's Bluetooth settings."
            textSize = 13f
            alpha = 0.8f
            setPadding(0, dp(4), 0, 0)
        }
        cardBody.addView(statusTitle)
        cardBody.addView(statusSub)
        card.addView(cardBody)
        root.addView(card, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(16) })

        // Primary Start/Stop button
        toggleBtn = MaterialButton(this).apply {
            text = "Start Page Turner"
            textSize = 16f
            minHeight = dp(56)
            setOnClickListener { onToggleClicked() }
        }
        root.addView(toggleBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(12) })

        // Manual test buttons
        val testRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        prevBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "◀ Prev Page"
            setOnClickListener { PageTurnerService.sendManualTurn(this@MainActivity, next = false) }
        }
        nextBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Next Page ▶"
            setOnClickListener { PageTurnerService.sendManualTurn(this@MainActivity, next = true) }
        }
        testRow.addView(prevBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })
        testRow.addView(nextBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(6)
        })
        root.addView(testRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(18) })

        // HID key preset selector
        presetBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            setOnClickListener { showPresetPicker() }
        }
        root.addView(presetBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(12) })

        // Options
        val swapSwitch = MaterialSwitch(this).apply {
            text = "Swap volume buttons (Vol Up = Next)"
            isChecked = TurnerState.isSwapVolume(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                TurnerState.setSwapVolume(this@MainActivity, checked)
                TurnerState.log(if (checked) "Mapped: Vol Up = Next, Vol Down = Prev" else "Mapped: Vol Down = Next, Vol Up = Prev")
            }
        }
        root.addView(swapSwitch, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(8) })

        val hapticSwitch = MaterialSwitch(this).apply {
            text = "Haptic tick on page turn"
            isChecked = TurnerState.isHapticEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                TurnerState.setHapticEnabled(this@MainActivity, checked)
            }
        }
        root.addView(hapticSwitch, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(12) })

        // Battery optimization shortcut
        batteryBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Allow unrestricted background (for screen-off)"
            setOnClickListener { requestIgnoreBatteryOptimizations() }
        }
        root.addView(batteryBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(18) })

        // Recent events log
        val logLabel = TextView(this).apply {
            text = "ACTIVITY LOG"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            alpha = 0.65f
            setPadding(0, 0, 0, dp(6))
        }
        root.addView(logLabel)

        logView = TextView(this).apply {
            text = "—"
            textSize = 12f
            typeface = Typeface.MONOSPACE
            alpha = 0.85f
        }
        root.addView(logView)

        return ScrollView(this).apply { addView(root) }
    }

    private fun showPresetPicker() {
        val presets = TurnerState.KeyPreset.entries
        val labels = presets.map { it.label }.toTypedArray()
        val currentIdx = presets.indexOf(TurnerState.keyPreset(this)).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("HID Key Preset")
            .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                val chosen = presets[which]
                TurnerState.setKeyPreset(this, chosen)
                TurnerState.log("Key preset: ${chosen.label}")
                updatePresetButton()
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun updatePresetButton() {
        val preset = TurnerState.keyPreset(this)
        presetBtn.text = "Keys: ${preset.label}"
    }

    private fun requiredPermissions(): Array<String> {
        val list = mutableListOf(
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list += Manifest.permission.POST_NOTIFICATIONS
        }
        return list.toTypedArray()
    }

    private fun onToggleClicked() {
        if (TurnerState.snapshot.running) {
            PageTurnerService.stop(this)
            return
        }
        val missing = requiredPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permLauncher.launch(missing.toTypedArray())
        } else {
            PageTurnerService.start(this)
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestIgnoreBatteryOptimizations() {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
        startActivity(intent)
    }

    private fun updateBatteryButton() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val unrestricted = pm.isIgnoringBatteryOptimizations(packageName)
        batteryBtn.isEnabled = !unrestricted
        batteryBtn.text = if (unrestricted) {
            "Background unrestricted ✓"
        } else {
            "Allow unrestricted background (for screen-off)"
        }
    }

    private fun render(snap: TurnerState.Snapshot) {
        statusTitle.text = snap.statusText
        statusSub.text = when (snap.phase) {
            TurnerState.BlePhase.STOPPED ->
                "Tap Start, then pair from your e-reader's Bluetooth page-turner settings."
            TurnerState.BlePhase.ADVERTISING ->
                "On your reader: Bluetooth Page Turner → Scan → pick \"${snap.advertisedName}\".\nIf Android asks for a pairing PIN (CrossPlay/CrossPoint), enter 123456."
            TurnerState.BlePhase.CONNECTED ->
                "Connected to ${snap.peerInfo}. If Android prompts for a pairing PIN, enter 123456."
            TurnerState.BlePhase.READY ->
                "Connected to ${snap.peerInfo}. You can lock your phone and use Volume Down/Up to turn pages!"
            TurnerState.BlePhase.ERROR ->
                "Make sure Bluetooth is on and permissions are granted, then tap Start."
        }
        toggleBtn.text = if (snap.running) "Stop Page Turner" else "Start Page Turner"
        val ready = snap.phase == TurnerState.BlePhase.READY
        prevBtn.isEnabled = ready
        nextBtn.isEnabled = ready
        logView.text = if (snap.lastEvents.isEmpty()) "—" else snap.lastEvents.joinToString("\n")
    }
}
