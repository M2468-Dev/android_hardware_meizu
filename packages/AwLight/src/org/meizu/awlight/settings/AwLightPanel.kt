/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight.settings

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.ShapeAppearanceModel
import com.google.android.material.slider.Slider
import java.text.NumberFormat
import kotlin.math.roundToInt
import org.meizu.awlight.AwLightSettingsActivity
import org.meizu.awlight.R
import org.meizu.awlight.manager.AwLightController
import org.meizu.awlight.preference.LightColorChip
import org.meizu.awlight.utils.LightPreferences

class AwLightPanel(private val activity: Activity, private val controller: AwLightController) {
    private val scroll: BoundedScrollView
    private val ring: MaterialSwitch
    private val brightness: Slider
    private val patterns: MaterialButtonToggleGroup
    private val patternButtons: Array<MaterialButton>
    private val colors: GridLayout
    private val colorChips: Array<LightColorChip>
    private val observer = AwLightController.Observer(::render)
    private var state: AwLightController.Snapshot? = null
    private var started = false
    private var rendering = false
    private var draggingBrightness = false
    private var lastSliderHapticTime = 0L
    private val updateBrightness = Runnable(::updateTemporaryBrightness)

    init {
        val segmented = activity.resources.getBoolean(R.bool.config_segmented_ring)
        val surfaceColor =
            activity.getColor(com.android.internal.R.color.materialColorSurfaceBright)
        val onSurface = themeColor(com.google.android.material.R.attr.colorOnSurface, Color.BLACK)
        val surface =
            FrameLayout(activity).apply {
                val shape =
                    ShapeAppearanceModel.builder().setAllCornerSizes(dp(28).toFloat()).build()
                background =
                    MaterialShapeDrawable(shape).apply {
                        fillColor = ColorStateList.valueOf(surfaceColor)
                    }
                clipToOutline = true
            }
        scroll = BoundedScrollView(activity)
        surface.addView(scroll, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val content =
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(24), dp(22), dp(24), dp(18))
            }
        scroll.addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val title =
            TextView(activity).apply {
                setText(R.string.app_name)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                setTextColor(onSurface)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                isAccessibilityHeading = true
            }
        content.addView(title, row(14))

        ring =
            MaterialSwitch(activity).apply {
                setText(R.string.app_name)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                minHeight = dp(56)
                setOnCheckedChangeListener { _, checked ->
                    if (!rendering) controller.setManualEnabled(checked)
                }
            }
        content.addView(ring, row(12))
        brightness = brightnessSlider()
        content.addView(brightness, row(12))

        patterns =
            MaterialButtonToggleGroup(activity).apply {
                isBaselineAligned = false
                gravity = Gravity.CENTER_VERTICAL
                isSingleSelection = true
                isSelectionRequired = true
            }
        patternButtons =
            Array(if (segmented) MODE_NAMES.size else 2) { index ->
                patternButton(index).also { patterns.addView(it) }
            }
        patterns.addOnButtonCheckedListener { _, checkedId, checked ->
            if (rendering || !checked) return@addOnButtonCheckedListener
            val index = patternButtons.indexOfFirst { it.id == checkedId }
            if (index >= 0) {
                patternButtons[index].performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)
                controller.setManualEffect(LightPreferences.MANUAL_EFFECTS[index])
            }
        }
        content.addView(patterns, row(12))

        colors = GridLayout(activity)
        colorChips =
            Array(LightColorChip.COUNT) { index ->
                LightColorChip(activity, index, controller::setManualColor).also {
                    colors.addView(it)
                }
            }
        content.addView(colors, row(8))

        val close =
            MaterialButton(activity).apply {
                setText(com.android.internal.R.string.close_button_text)
                isAllCaps = false
                minHeight = dp(48)
                cornerRadius = dp(24)
                setOnClickListener { activity.finish() }
            }
        val closeParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
        closeParams.gravity = Gravity.END
        content.addView(close, closeParams)
        activity.setContentView(surface)
    }

    private fun brightnessSlider() =
        Slider(activity).apply {
            val percent =
                NumberFormat.getPercentInstance(activity.resources.configuration.locales[0])
            percent.maximumFractionDigits = 0
            id = View.generateViewId()
            contentDescription = activity.getText(R.string.auto_brightness)
            valueTo = 100f
            stepSize = 1f
            isTickVisible = false
            setLabelFormatter { percent.format(it / 100.0) }
            addOnChangeListener { slider, _, fromUser ->
                if (!fromUser || rendering) return@addOnChangeListener
                performSliderHaptic()
                if (draggingBrightness) {
                    slider.removeCallbacks(updateBrightness)
                    slider.postOnAnimation(updateBrightness)
                } else {
                    commitBrightness()
                }
            }
            addOnSliderTouchListener(
                object : Slider.OnSliderTouchListener {
                    override fun onStartTrackingTouch(slider: Slider) {
                        draggingBrightness = true
                    }

                    override fun onStopTrackingTouch(slider: Slider) {
                        draggingBrightness = false
                        slider.removeCallbacks(updateBrightness)
                        commitBrightness()
                    }
                }
            )
        }

    private fun patternButton(index: Int): MaterialButton {
        val style = com.google.android.material.R.attr.materialButtonOutlinedStyle
        return MaterialButton(activity, null, style).apply {
            id = View.generateViewId()
            contentDescription = activity.getText(MODE_NAMES[index])
            tooltipText = contentDescription
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            setPaddingRelative(dp(8), dp(8), dp(8), dp(8))
            iconSize = dp(24)
            iconPadding = 0
            insetTop = 0
            insetBottom = 0
            cornerRadius = dp(18)
        }
    }

    fun start() {
        if (started) return
        configureWindow()
        started = true
        render(controller.snapshot)
        if (!activity.isFinishing) controller.addObserver(observer)
    }

    fun stop() {
        brightness.removeCallbacks(updateBrightness)
        if (draggingBrightness) commitBrightness()
        controller.clearTemporaryManualBrightness()
        started = false
        draggingBrightness = false
        controller.removeObserver(observer)
    }

    private fun configureWindow() {
        val manager = checkNotNull(activity.getSystemService(WindowManager::class.java))
        val metrics = manager.currentWindowMetrics
        val bounds = metrics.bounds
        val insets =
            metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
        val availableWidth = maxOf(1, bounds.width() - insets.left - insets.right)
        val availableHeight = maxOf(1, bounds.height() - insets.top - insets.bottom)
        val width = maxOf(1, minOf(dp(560), (availableWidth * 0.92f).roundToInt()))
        scroll.maximumHeight = maxOf(1, (availableHeight * 0.8f).roundToInt())
        val vertical = width - dp(48) < dp(144)
        patterns.orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        for ((index, button) in patternButtons.withIndex()) {
            button.layoutParams =
                LinearLayout.LayoutParams(
                    if (vertical) MATCH_PARENT else 0,
                    WRAP_CONTENT,
                    if (vertical) 0f else 1f,
                )
            button.iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            button.setIconResource(MODE_ICONS[index])
            button.minHeight = dp(56)
        }
        val columns = ((width - dp(48)) / dp(52)).coerceIn(1, 5)
        colors.columnCount = GridLayout.UNDEFINED
        for ((index, chip) in colorChips.withIndex()) {
            val params =
                GridLayout.LayoutParams(
                    GridLayout.spec(index / columns, GridLayout.CENTER),
                    GridLayout.spec(index % columns, GridLayout.CENTER, 1f),
                )
            params.width = dp(48)
            params.height = dp(48)
            params.setMargins(dp(2), dp(3), dp(2), dp(3))
            chip.layoutParams = params
        }
        colors.columnCount = columns
        activity.window.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.CENTER)
            setLayout(width, WRAP_CONTENT)
        }
    }

    private fun performSliderHaptic() {
        val now = SystemClock.uptimeMillis()
        if (now - lastSliderHapticTime < SLIDER_HAPTIC_INTERVAL_MS) return
        brightness.performHapticFeedback(HapticFeedbackConstants.SEGMENT_FREQUENT_TICK)
        lastSliderHapticTime = now
    }

    private fun updateTemporaryBrightness() {
        if (started && draggingBrightness && state?.canEdit == true) {
            controller.setTemporaryManualBrightness(brightness.value / 100f)
        }
    }

    private fun commitBrightness() {
        if (started && state?.canEdit == true)
            controller.setManualBrightness(brightness.value / 100f)
    }

    private fun render(state: AwLightController.Snapshot) {
        if (!started) return
        this.state = state
        if (!state.canEdit && !AwLightSettingsActivity.canOpen(activity)) {
            activity.finish()
            return
        }
        rendering = true
        try {
            ring.isChecked = state.manualRequested
            ring.isEnabled = state.canToggleManual
            ring.stateDescription =
                if (state.manualRequested && state.safetyBlocked) {
                    activity.getString(R.string.safety_blocked)
                } else null
            if (!draggingBrightness)
                brightness.value = Math.round(state.manualBrightness * 100).toFloat()
            brightness.isEnabled = state.canEdit
            for ((index, button) in patternButtons.withIndex()) {
                button.isEnabled = state.canEdit
                if (LightPreferences.MANUAL_EFFECTS[index] == state.preferences.manualEffect) {
                    patterns.check(button.id)
                }
            }
            val solid = state.preferences.manualEffect == 47
            colors.visibility = if (solid) View.VISIBLE else View.GONE
            for (chip in colorChips) {
                chip.isEnabled = state.canEdit && solid
                chip.setChecked(chip.color == state.preferences.manualColor)
            }
        } finally {
            rendering = false
        }
    }

    private fun themeColor(attribute: Int, fallback: Int): Int {
        val values = activity.obtainStyledAttributes(intArrayOf(attribute))
        return try {
            values.getColor(0, fallback)
        } finally {
            values.recycle()
        }
    }

    private fun row(bottom: Int) =
        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(bottom) }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()

    private class BoundedScrollView(context: Context) : ScrollView(context) {
        var maximumHeight = Int.MAX_VALUE
            set(value) {
                field = value
                requestLayout()
            }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val size = MeasureSpec.getSize(heightMeasureSpec)
            val limit =
                if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
                    maximumHeight
                } else {
                    minOf(maximumHeight, size)
                }
            super.onMeasure(
                widthMeasureSpec,
                MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST),
            )
        }
    }

    private companion object {
        const val SLIDER_HAPTIC_INTERVAL_MS = 40L
        val MODE_NAMES = intArrayOf(R.string.mode_solid, R.string.mode_cycle, R.string.mode_rotate)
        val MODE_ICONS =
            intArrayOf(
                R.drawable.ic_light_ring,
                R.drawable.ic_pattern_cycle,
                R.drawable.ic_pattern_rotate,
            )
    }
}
