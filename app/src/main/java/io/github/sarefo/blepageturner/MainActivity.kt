package io.github.sarefo.blepageturner

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.widget.ImageViewCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch

class MainActivity : AppCompatActivity() {

    private companion object {
        val COLOR_BG = Color.parseColor("#050507")
        val COLOR_SHEET_BG = Color.parseColor("#11141C")
        val COLOR_CARD_BG = Color.parseColor("#171B25")
        val COLOR_CARD_STROKE = Color.parseColor("#252C3B")

        val COLOR_PREV_FILL_READY = Color.parseColor("#120E09")
        val COLOR_PREV_STROKE_READY = Color.parseColor("#36291A")
        val COLOR_PREV_FILL_IDLE = Color.parseColor("#0C0A08")
        val COLOR_PREV_STROKE_IDLE = Color.parseColor("#201A12")
        val COLOR_PREV_ICON_READY = Color.parseColor("#C7A97C")
        val COLOR_PREV_LABEL_READY = Color.parseColor("#8F7755")
        val COLOR_PREV_DIM = Color.parseColor("#544736")

        val COLOR_NEXT_FILL_READY = Color.parseColor("#1A130A")
        val COLOR_NEXT_STROKE_READY = Color.parseColor("#6B4A1B")
        val COLOR_NEXT_FILL_WAIT = Color.parseColor("#120E09")
        val COLOR_NEXT_STROKE_WAIT = Color.parseColor("#3E2D15")
        val COLOR_NEXT_FILL_OFF = Color.parseColor("#0F0C08")
        val COLOR_NEXT_STROKE_OFF = Color.parseColor("#292014")
        val COLOR_NEXT_ICON_READY = Color.parseColor("#F8D28B")
        val COLOR_NEXT_LABEL_READY = Color.parseColor("#C79B52")
        val COLOR_NEXT_ICON_WAIT = Color.parseColor("#856B45")
        val COLOR_NEXT_LABEL_WAIT = Color.parseColor("#6E593A")
        val COLOR_NEXT_ICON_OFF = Color.parseColor("#63523B")
        val COLOR_NEXT_LABEL_OFF = Color.parseColor("#524432")
        val COLOR_NEXT_HINT = Color.parseColor("#8A7456")

        val COLOR_AMBER_FLASH_NEXT = Color.parseColor("#F59E0B")
        val COLOR_AMBER_FLASH_PREV = Color.parseColor("#D97706")

        val COLOR_EMERALD = Color.parseColor("#34D399")
        val COLOR_EMERALD_SOFT = Color.parseColor("#6EE7B7")
        val COLOR_EMERALD_PILL_BG = Color.parseColor("#112B22")
        val COLOR_EMERALD_PILL_STROKE = Color.parseColor("#266651")

        val COLOR_AMBER = Color.parseColor("#FBBF24")
        val COLOR_CORAL = Color.parseColor("#F87171")
        val COLOR_SLATE = Color.parseColor("#525B6B")

        val COLOR_PILL_OFF_BG = Color.parseColor("#141821")
        val COLOR_PILL_OFF_STROKE = Color.parseColor("#262D3B")

        val COLOR_TEXT_PRIMARY = Color.parseColor("#E6EBF2")
        val COLOR_TEXT_SECONDARY = Color.parseColor("#8893A5")
        val COLOR_TEXT_MUTED = Color.parseColor("#5B6578")
    }

    private lateinit var statusDot: View
    private lateinit var statusLabel: TextView
    private lateinit var statusDetail: TextView
    private lateinit var statusContainer: LinearLayout

    private lateinit var powerPill: LinearLayout
    private lateinit var powerIcon: ImageView
    private lateinit var powerText: TextView

    private lateinit var prevZone: FrameLayout
    private lateinit var prevFlash: View
    private lateinit var prevIcon: ImageView
    private lateinit var prevLabel: TextView

    private lateinit var nextZone: FrameLayout
    private lateinit var nextFlash: View
    private lateinit var nextIcon: ImageView
    private lateinit var nextLabel: TextView
    private lateinit var nextHint: TextView

    private var dotPulseAnimator: ObjectAnimator? = null
    private var sheetRefs: SheetRefs? = null
    private var lastRenderedPhase: TurnerState.BlePhase? = null
    private var lastRenderedRunning: Boolean? = null

    private class SheetRefs(
        val dialog: BottomSheetDialog,
        val statusTitle: TextView,
        val statusSub: TextView,
        val presetBtn: MaterialButton,
        val batteryBtn: MaterialButton,
        val logView: TextView,
    )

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
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        applyKeepScreenOn()
        setContentView(buildUi())
    }

    override fun onStart() {
        super.onStart()
        TurnerState.addListener(stateListener)
        updateSheetDynamicRows()
    }

    override fun onResume() {
        super.onResume()
        updateSheetDynamicRows()
    }

    override fun onStop() {
        stopDotPulse()
        TurnerState.removeListener(stateListener)
        super.onStop()
    }

    override fun onDestroy() {
        sheetRefs?.dialog?.dismiss()
        sheetRefs = null
        super.onDestroy()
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
                if (TurnerState.snapshot.phase == TurnerState.BlePhase.READY) {
                    flashPad(if (nextPage) nextFlash else prevFlash)
                }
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
    private fun dpf(value: Float): Float = value * resources.displayMetrics.density

    private fun applyKeepScreenOn() {
        if (TurnerState.isKeepScreenOn(this)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(COLOR_BG)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            v.setPadding(insets.left, insets.top, insets.right, insets.bottom)
            WindowInsetsCompat.CONSUMED
        }

        root.addView(
            buildTopBar(),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val padContainer = LinearLayout(this).apply {
            orientation = if (isLandscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(12))
            clipChildren = false
            clipToPadding = false
        }

        prevZone = buildTapZone(isNext = false)
        nextZone = buildTapZone(isNext = true)

        val prevLp = if (isLandscape) {
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 40f).apply {
                marginEnd = dp(7)
            }
        } else {
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 40f).apply {
                bottomMargin = dp(7)
            }
        }
        val nextLp = if (isLandscape) {
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 60f).apply {
                marginStart = dp(7)
            }
        } else {
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 60f).apply {
                topMargin = dp(7)
            }
        }

        padContainer.addView(prevZone, prevLp)
        padContainer.addView(nextZone, nextLp)

        root.addView(
            padContainer,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f),
        )

        return root
    }

    private fun buildTopBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(14), dp(8))
            minimumHeight = dp(56)
        }

        statusContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            contentDescription = "Connection status and settings"
            setOnClickListener { showSettingsSheet() }
        }

        statusDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_SLATE)
            }
        }
        statusContainer.addView(statusDot, LinearLayout.LayoutParams(dp(9), dp(9)))

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, dp(10), 0)
        }
        statusLabel = TextView(this).apply {
            text = "Off"
            textSize = 15f
            setTextColor(COLOR_TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        statusDetail = TextView(this).apply {
            textSize = 11.5f
            setTextColor(COLOR_TEXT_SECONDARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        textCol.addView(statusLabel)
        textCol.addView(statusDetail)
        statusContainer.addView(
            textCol,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )

        bar.addView(
            statusContainer,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )

        // Compact Power ON/OFF pill
        powerPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            minimumHeight = dp(40)
            setPadding(dp(14), 0, dp(14), 0)
            isClickable = true
            isFocusable = true
            contentDescription = "Toggle BLE Page Turner"
            background = roundedRipple(
                fillColor = COLOR_PILL_OFF_BG,
                strokeColor = COLOR_PILL_OFF_STROKE,
                strokeWidthPx = dp(1),
                radiusPx = dpf(20f),
                rippleColor = 0x24FFFFFF,
            )
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onToggleClicked()
            }
        }
        powerIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_power)
            ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(COLOR_TEXT_SECONDARY))
        }
        powerText = TextView(this).apply {
            text = "OFF"
            textSize = 12.5f
            letterSpacing = 0.08f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(COLOR_TEXT_SECONDARY)
            setPadding(dp(6), 0, 0, 0)
        }
        powerPill.addView(powerIcon, LinearLayout.LayoutParams(dp(16), dp(16)))
        powerPill.addView(powerText)
        bar.addView(
            powerPill,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(40),
            ),
        )

        // Compact Settings/Info icon button
        val settingsBtn = FrameLayout(this).apply {
            isClickable = true
            isFocusable = true
            contentDescription = "Settings and pairing help"
            background = roundedRipple(
                fillColor = COLOR_PILL_OFF_BG,
                strokeColor = COLOR_PILL_OFF_STROKE,
                strokeWidthPx = dp(1),
                radiusPx = dpf(20f),
                rippleColor = 0x24FFFFFF,
            )
            setOnClickListener { showSettingsSheet() }
        }
        val settingsIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_settings)
            ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(COLOR_TEXT_SECONDARY))
        }
        settingsBtn.addView(
            settingsIcon,
            FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER),
        )
        bar.addView(
            settingsBtn,
            LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                marginStart = dp(8)
            },
        )

        return bar
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildTapZone(isNext: Boolean): FrameLayout {
        val zone = FrameLayout(this).apply {
            isClickable = true
            isFocusable = true
            contentDescription = if (isNext) "Next page" else "Previous page"
            background = roundedRipple(
                fillColor = if (isNext) COLOR_NEXT_FILL_OFF else COLOR_PREV_FILL_IDLE,
                strokeColor = if (isNext) COLOR_NEXT_STROKE_OFF else COLOR_PREV_STROKE_IDLE,
                strokeWidthPx = dp(1),
                radiusPx = dpf(28f),
                rippleColor = if (isNext) 0x26F59E0B else 0x1AF59E0B,
            )
        }

        val flash = View(this).apply {
            alpha = 0f
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(28f)
                setColor(if (isNext) COLOR_AMBER_FLASH_NEXT else COLOR_AMBER_FLASH_PREV)
            }
        }
        zone.addView(
            flash,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(16), dp(24), dp(16))
        }

        val iconSize = if (isNext) dp(68) else dp(52)
        val icon = ImageView(this).apply {
            setImageResource(if (isNext) R.drawable.ic_chevron_next else R.drawable.ic_chevron_prev)
            ImageViewCompat.setImageTintList(
                this,
                ColorStateList.valueOf(if (isNext) COLOR_NEXT_ICON_OFF else COLOR_PREV_DIM),
            )
        }
        content.addView(icon, LinearLayout.LayoutParams(iconSize, iconSize))

        val label = TextView(this).apply {
            text = if (isNext) "NEXT" else "PREV"
            textSize = if (isNext) 14f else 13f
            letterSpacing = if (isNext) 0.26f else 0.24f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(if (isNext) COLOR_NEXT_LABEL_OFF else COLOR_PREV_DIM)
            gravity = Gravity.CENTER
            setPadding(0, dp(if (isNext) 10 else 8), 0, 0)
        }
        content.addView(
            label,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        if (isNext) {
            nextFlash = flash
            nextIcon = icon
            nextLabel = label
            nextHint = TextView(this).apply {
                text = "Tap to turn on"
                textSize = 12.5f
                setTextColor(COLOR_NEXT_HINT)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(14), 0, 0)
            }
            content.addView(
                nextHint,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        } else {
            prevFlash = flash
            prevIcon = icon
            prevLabel = label
        }

        zone.addView(
            content,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ),
        )

        // Subtle physical press scale while letting RippleDrawable and OnClickListener work natively.
        zone.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(0.985f)
                        .scaleY(0.985f)
                        .setDuration(60L)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(120L)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
            }
            false
        }

        zone.setOnClickListener { onPadTapped(isNext = isNext, zone = zone) }

        return zone
    }

    private fun onPadTapped(isNext: Boolean, zone: View) {
        val snap = TurnerState.snapshot
        when {
            snap.phase == TurnerState.BlePhase.READY -> {
                // Single crisp haptic comes from PageTurnerService.buzz(next) once HID report sends.
                flashPad(if (isNext) nextFlash else prevFlash)
                PageTurnerService.sendManualTurn(this, next = isNext)
            }
            !snap.running -> {
                zone.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                flashPad(if (isNext) nextFlash else prevFlash)
                onToggleClicked()
            }
            else -> {
                // Running, still waiting for reader to connect / subscribe.
                zone.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                pulseWaitingFeedback()
            }
        }
    }

    private fun flashPad(flashView: View) {
        flashView.animate().cancel()
        flashView.alpha = 0.16f
        flashView.animate()
            .alpha(0f)
            .setDuration(220L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun pulseWaitingFeedback() {
        statusContainer.animate().cancel()
        statusContainer.alpha = 0.45f
        statusContainer.animate().alpha(1f).setDuration(260L).start()

        if (nextHint.visibility == View.VISIBLE) {
            nextHint.animate().cancel()
            nextHint.scaleX = 1.05f
            nextHint.scaleY = 1.05f
            nextHint.setTextColor(COLOR_AMBER)
            nextHint.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(260L)
                .withEndAction {
                    nextHint.setTextColor(COLOR_NEXT_HINT)
                }
                .start()
        }
    }

    private fun roundedRipple(
        fillColor: Int,
        strokeColor: Int,
        strokeWidthPx: Int,
        radiusPx: Float,
        rippleColor: Int,
    ): Drawable {
        val content = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fillColor)
            setStroke(strokeWidthPx, strokeColor)
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(Color.WHITE)
        }
        return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
    }

    private fun startDotPulse() {
        if (dotPulseAnimator?.isRunning == true) return
        dotPulseAnimator = ObjectAnimator.ofFloat(statusDot, View.ALPHA, 1f, 0.28f).apply {
            duration = 1050L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            start()
        }
    }

    private fun stopDotPulse() {
        dotPulseAnimator?.cancel()
        dotPulseAnimator = null
        if (::statusDot.isInitialized) {
            statusDot.alpha = 1f
        }
    }

    private fun showSettingsSheet() {
        sheetRefs?.dialog?.dismiss()

        val dialog = BottomSheetDialog(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(28))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadii = floatArrayOf(
                    dpf(24f), dpf(24f),
                    dpf(24f), dpf(24f),
                    0f, 0f,
                    0f, 0f,
                )
                setColor(COLOR_SHEET_BG)
            }
        }

        // Drag handle
        val handle = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(2f)
                setColor(Color.parseColor("#323A4A"))
            }
        }
        container.addView(
            handle,
            LinearLayout.LayoutParams(dp(38), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(16)
            },
        )

        val title = TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 20f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(COLOR_TEXT_PRIMARY)
        }
        container.addView(title)

        val subtitle = TextView(this).apply {
            text = "Volume buttons also turn pages with the screen locked."
            textSize = 13f
            setTextColor(COLOR_TEXT_SECONDARY)
            setPadding(0, dp(3), 0, dp(16))
        }
        container.addView(subtitle)

        // Pairing & status card
        val infoCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(16f)
                setColor(COLOR_CARD_BG)
                setStroke(dp(1), COLOR_CARD_STROKE)
            }
        }
        val sheetStatusTitle = TextView(this).apply {
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(COLOR_TEXT_PRIMARY)
        }
        val sheetStatusSub = TextView(this).apply {
            textSize = 13f
            setTextColor(COLOR_TEXT_SECONDARY)
            setLineSpacing(dpf(2f), 1f)
            setPadding(0, dp(5), 0, 0)
        }
        infoCard.addView(sheetStatusTitle)
        infoCard.addView(sheetStatusSub)
        container.addView(
            infoCard,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(16) },
        )

        // Switches
        val keepAwakeSwitch = MaterialSwitch(this).apply {
            text = "Keep screen awake while open"
            setTextColor(COLOR_TEXT_PRIMARY)
            isChecked = TurnerState.isKeepScreenOn(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                TurnerState.setKeepScreenOn(this@MainActivity, checked)
                applyKeepScreenOn()
            }
        }
        container.addView(
            keepAwakeSwitch,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(6) },
        )

        val swapSwitch = MaterialSwitch(this).apply {
            text = "Swap volume buttons (Vol Up = Next)"
            setTextColor(COLOR_TEXT_PRIMARY)
            isChecked = TurnerState.isSwapVolume(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                TurnerState.setSwapVolume(this@MainActivity, checked)
                TurnerState.log(
                    if (checked) "Mapped: Vol Up = Next, Vol Down = Prev"
                    else "Mapped: Vol Down = Next, Vol Up = Prev",
                )
            }
        }
        container.addView(
            swapSwitch,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(6) },
        )

        val hapticSwitch = MaterialSwitch(this).apply {
            text = "Haptic feedback (click = Next, double = Prev)"
            setTextColor(COLOR_TEXT_PRIMARY)
            isChecked = TurnerState.isHapticEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                TurnerState.setHapticEnabled(this@MainActivity, checked)
            }
        }
        container.addView(
            hapticSwitch,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(14) },
        )

        // HID Key Preset
        val presetBtn = MaterialButton(
            this,
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle,
        ).apply {
            setTextColor(COLOR_TEXT_PRIMARY)
            strokeColor = ColorStateList.valueOf(COLOR_CARD_STROKE)
            cornerRadius = dp(14)
            setOnClickListener { showPresetPicker() }
        }
        container.addView(
            presetBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) },
        )

        // Unrestricted background
        val batteryBtn = MaterialButton(
            this,
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle,
        ).apply {
            setTextColor(COLOR_TEXT_PRIMARY)
            strokeColor = ColorStateList.valueOf(COLOR_CARD_STROKE)
            cornerRadius = dp(14)
            setOnClickListener { requestIgnoreBatteryOptimizations() }
        }
        container.addView(
            batteryBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(18) },
        )

        // Activity log
        val logLabel = TextView(this).apply {
            text = "ACTIVITY LOG"
            textSize = 11.5f
            letterSpacing = 0.14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(COLOR_TEXT_MUTED)
            setPadding(0, 0, 0, dp(8))
        }
        container.addView(logLabel)

        val logView = TextView(this).apply {
            text = "—"
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(COLOR_TEXT_SECONDARY)
            setLineSpacing(dpf(2f), 1f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(12f)
                setColor(Color.parseColor("#0B0D13"))
                setStroke(dp(1), Color.parseColor("#1C212D"))
            }
        }
        container.addView(
            logView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            addView(container)
        }

        dialog.setContentView(scroll)
        dialog.window?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.setBackgroundColor(Color.TRANSPARENT)
        dialog.behavior.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
        }
        dialog.setOnDismissListener {
            sheetRefs = null
        }

        sheetRefs = SheetRefs(
            dialog = dialog,
            statusTitle = sheetStatusTitle,
            statusSub = sheetStatusSub,
            presetBtn = presetBtn,
            batteryBtn = batteryBtn,
            logView = logView,
        )
        renderSheet(TurnerState.snapshot)
        updateSheetDynamicRows()
        dialog.show()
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
                updateSheetDynamicRows()
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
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

    private fun updateSheetDynamicRows() {
        val refs = sheetRefs ?: return
        val preset = TurnerState.keyPreset(this)
        refs.presetBtn.text = "Keys: ${preset.label}"

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val unrestricted = pm.isIgnoringBatteryOptimizations(packageName)
        refs.batteryBtn.isEnabled = !unrestricted
        refs.batteryBtn.text = if (unrestricted) {
            "Background unrestricted ✓"
        } else {
            "Allow unrestricted background (for screen-off)"
        }
    }

    private fun render(snap: TurnerState.Snapshot) {
        val ready = snap.phase == TurnerState.BlePhase.READY
        val waiting = snap.phase == TurnerState.BlePhase.ADVERTISING ||
            snap.phase == TurnerState.BlePhase.CONNECTED

        // Status dot + pulsing
        val dotColor = when (snap.phase) {
            TurnerState.BlePhase.READY -> COLOR_EMERALD
            TurnerState.BlePhase.ADVERTISING, TurnerState.BlePhase.CONNECTED -> COLOR_AMBER
            TurnerState.BlePhase.ERROR -> COLOR_CORAL
            TurnerState.BlePhase.STOPPED -> COLOR_SLATE
        }
        (statusDot.background as? GradientDrawable)?.setColor(dotColor)
        if (waiting) startDotPulse() else stopDotPulse()

        // Concise top bar status text
        statusLabel.text = when (snap.phase) {
            TurnerState.BlePhase.READY -> "Connected"
            TurnerState.BlePhase.CONNECTED -> "Connecting…"
            TurnerState.BlePhase.ADVERTISING -> "Waiting for X4 Pro"
            TurnerState.BlePhase.ERROR -> "Bluetooth error"
            TurnerState.BlePhase.STOPPED -> "Off"
        }
        val detail = when (snap.phase) {
            TurnerState.BlePhase.READY -> snap.peerInfo.ifBlank { "Ready" }
            TurnerState.BlePhase.ADVERTISING -> snap.advertisedName.takeIf { it.isNotBlank() }?.let { "As \"$it\"" }.orEmpty()
            TurnerState.BlePhase.ERROR -> "Tap ON to retry"
            else -> ""
        }
        if (detail.isNotEmpty()) {
            statusDetail.text = detail
            statusDetail.visibility = View.VISIBLE
        } else {
            statusDetail.visibility = View.GONE
        }

        val phaseOrRunChanged = snap.phase != lastRenderedPhase || snap.running != lastRenderedRunning
        lastRenderedPhase = snap.phase
        lastRenderedRunning = snap.running

        if (phaseOrRunChanged) {
            // Power ON/OFF pill
            if (snap.running) {
                powerText.text = "ON"
                powerText.setTextColor(COLOR_EMERALD_SOFT)
                ImageViewCompat.setImageTintList(powerIcon, ColorStateList.valueOf(COLOR_EMERALD_SOFT))
                powerPill.background = roundedRipple(
                    fillColor = COLOR_EMERALD_PILL_BG,
                    strokeColor = COLOR_EMERALD_PILL_STROKE,
                    strokeWidthPx = dp(1),
                    radiusPx = dpf(20f),
                    rippleColor = 0x2634D399,
                )
            } else {
                powerText.text = "OFF"
                powerText.setTextColor(COLOR_TEXT_SECONDARY)
                ImageViewCompat.setImageTintList(powerIcon, ColorStateList.valueOf(COLOR_TEXT_SECONDARY))
                powerPill.background = roundedRipple(
                    fillColor = COLOR_PILL_OFF_BG,
                    strokeColor = COLOR_PILL_OFF_STROKE,
                    strokeWidthPx = dp(1),
                    radiusPx = dpf(20f),
                    rippleColor = 0x24FFFFFF,
                )
            }

            // Blind-tap Prev / Next zone visuals (warm amber palette; rebuild only on state transitions so active ripples finish smoothly)
            prevZone.background = roundedRipple(
                fillColor = if (ready) COLOR_PREV_FILL_READY else COLOR_PREV_FILL_IDLE,
                strokeColor = if (ready) COLOR_PREV_STROKE_READY else COLOR_PREV_STROKE_IDLE,
                strokeWidthPx = dp(1),
                radiusPx = dpf(28f),
                rippleColor = if (ready) 0x22F59E0B else 0x16F59E0B,
            )
            ImageViewCompat.setImageTintList(
                prevIcon,
                ColorStateList.valueOf(if (ready) COLOR_PREV_ICON_READY else COLOR_PREV_DIM),
            )
            prevLabel.setTextColor(if (ready) COLOR_PREV_LABEL_READY else COLOR_PREV_DIM)

            val nextFill = when {
                ready -> COLOR_NEXT_FILL_READY
                waiting -> COLOR_NEXT_FILL_WAIT
                else -> COLOR_NEXT_FILL_OFF
            }
            val nextStroke = when {
                ready -> COLOR_NEXT_STROKE_READY
                waiting -> COLOR_NEXT_STROKE_WAIT
                else -> COLOR_NEXT_STROKE_OFF
            }
            nextZone.background = roundedRipple(
                fillColor = nextFill,
                strokeColor = nextStroke,
                strokeWidthPx = if (ready) dpf(1.5f).toInt().coerceAtLeast(1) else dp(1),
                radiusPx = dpf(28f),
                rippleColor = if (ready) 0x30F59E0B else 0x1EF59E0B,
            )
            ImageViewCompat.setImageTintList(
                nextIcon,
                ColorStateList.valueOf(
                    when {
                        ready -> COLOR_NEXT_ICON_READY
                        waiting -> COLOR_NEXT_ICON_WAIT
                        else -> COLOR_NEXT_ICON_OFF
                    },
                ),
            )
            nextLabel.setTextColor(
                when {
                    ready -> COLOR_NEXT_LABEL_READY
                    waiting -> COLOR_NEXT_LABEL_WAIT
                    else -> COLOR_NEXT_LABEL_OFF
                },
            )
        }

        val hintText = when (snap.phase) {
            TurnerState.BlePhase.READY -> null
            TurnerState.BlePhase.ADVERTISING -> "Waiting for X4 Pro…"
            TurnerState.BlePhase.CONNECTED -> "Connecting…"
            TurnerState.BlePhase.ERROR -> "Tap to retry"
            TurnerState.BlePhase.STOPPED -> "Tap to turn on"
        }
        if (hintText != null) {
            nextHint.text = hintText
            nextHint.visibility = View.VISIBLE
        } else {
            nextHint.visibility = View.GONE
        }

        renderSheet(snap)
    }

    private fun renderSheet(snap: TurnerState.Snapshot) {
        val refs = sheetRefs ?: return
        refs.statusTitle.text = snap.statusText
        refs.statusSub.text = when (snap.phase) {
            TurnerState.BlePhase.STOPPED ->
                "Tap ON (or either pad) to start, then pair from your e-reader's Bluetooth page-turner settings."
            TurnerState.BlePhase.ADVERTISING ->
                "On your reader: Bluetooth Page Turner → Scan → pick \"${snap.advertisedName}\".\nTap Pair if prompted (older firmware may ask for PIN 123456)."
            TurnerState.BlePhase.CONNECTED ->
                "Connected to ${snap.peerInfo}. Tap Pair if Android prompts (older firmware: PIN 123456)."
            TurnerState.BlePhase.READY ->
                "Connected to ${snap.peerInfo}. Tap PREV/NEXT blindly or lock your phone and use the Volume buttons."
            TurnerState.BlePhase.ERROR ->
                "Make sure Bluetooth is on and permissions are granted, then tap ON."
        }
        refs.logView.text = if (snap.lastEvents.isEmpty()) "—" else snap.lastEvents.joinToString("\n")
    }
}
