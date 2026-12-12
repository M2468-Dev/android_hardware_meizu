/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight.preference

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Checkable
import android.widget.RadioButton
import androidx.core.graphics.ColorUtils
import kotlin.math.roundToInt
import org.meizu.awlight.R
import org.meizu.awlight.utils.LightPreferences

class LightColorChip(context: Context, index: Int, onSelected: (Int) -> Unit) :
    View(context), Checkable {
    val color = LightPreferences.COLOR_PRESETS[DISPLAY_ORDER[index]]
    private val swatch = COLOR_SWATCHES[DISPLAY_ORDER[index]]
    private val surface = context.getColor(com.android.internal.R.color.materialColorSurfaceBright)
    private val onSurface = context.getColor(com.android.internal.R.color.materialColorOnSurface)
    private val accent = context.getColor(com.android.internal.R.color.materialColorPrimary)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val check = Path()
    private var checked = false

    init {
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = context.getText(COLOR_NAMES[DISPLAY_ORDER[index]])
        tooltipText = contentDescription
        val mask =
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
        background =
            RippleDrawable(
                ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 48)),
                null,
                mask,
            )
        setOnClickListener {
            if (!checked) {
                performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)
                onSelected(color)
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val x = width / 2f
        val y = height / 2f
        val radius = minOf(dp(17), minOf(x, y) - dp(6))
        paint.style = Paint.Style.FILL
        paint.color = swatch
        canvas.drawCircle(x, y, radius, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(1)
        paint.color = ColorUtils.blendARGB(surface, onSurface, 0.3f)
        canvas.drawCircle(x, y, radius, paint)
        if (checked || isFocused) {
            paint.strokeWidth = dp(2)
            paint.color = accent
            canvas.drawCircle(x, y, radius + dp(4), paint)
        }
        if (checked) {
            paint.color = if (Color.luminance(swatch) > 0.45f) Color.BLACK else Color.WHITE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            check.reset()
            check.moveTo(x - dp(6), y)
            check.lineTo(x - dp(1), y + dp(5))
            check.lineTo(x + dp(7), y - dp(5))
            canvas.drawPath(check, paint)
        }
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun setChecked(checked: Boolean) {
        if (this.checked == checked) return
        this.checked = checked
        isSelected = checked
        invalidate()
    }

    override fun isChecked() = checked

    override fun toggle() {
        setChecked(!checked)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = RadioButton::class.java.name
        info.isCheckable = true
        info.isChecked = checked
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt().toFloat()

    companion object {
        private val COLOR_NAMES =
            intArrayOf(
                R.string.color_white,
                R.string.color_red,
                R.string.color_green,
                R.string.color_blue,
                R.string.color_orange,
                R.string.color_yellow,
                R.string.color_pink,
                R.string.color_lime,
                R.string.color_cyan,
                R.string.color_purple,
            )
        // Stock reminder_light_ui_colors. IPC continues to use calibrated COLOR_PRESETS.
        private val COLOR_SWATCHES =
            intArrayOf(
                0xffffffff.toInt(),
                0xffff5757.toInt(),
                0xff59e742.toInt(),
                0xff26cbff.toInt(),
                0xffff833e.toInt(),
                0xfffff066.toInt(),
                0xfff051e0.toInt(),
                0xffabf137.toInt(),
                0xff50f0f2.toInt(),
                0xffc13dff.toInt(),
            )
        @JvmField val COUNT = COLOR_SWATCHES.size
        private val DISPLAY_ORDER = intArrayOf(0, 1, 4, 5, 6, 7, 2, 8, 3, 9)
    }
}
