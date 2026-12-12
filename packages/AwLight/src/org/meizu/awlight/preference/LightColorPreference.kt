/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight.preference

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.GridLayout
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import kotlin.math.roundToInt
import org.meizu.awlight.R
import org.meizu.awlight.utils.LightPreferences

class LightColorPreference(context: Context) : Preference(context) {
    private var value = LightPreferences.COLOR_PRESETS[0]
    private var grid: GridLayout? = null

    init {
        layoutResource = R.layout.preference_light_colors
        isSelectable = false
        isPersistent = false
    }

    fun setValue(value: Int) {
        if (this.value == value) return
        this.value = value
        updateChecked()
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val grid = holder.findViewById(R.id.light_color_grid) as GridLayout
        this.grid = grid
        grid.removeAllViews()
        repeat(LightColorChip.COUNT) { index ->
            val chip =
                LightColorChip(context, index) { color ->
                    if (callChangeListener(color)) setValue(color)
                }
            chip.isEnabled = isEnabled
            grid.addView(chip)
        }
        updateChecked()
    }

    override fun onDetached() {
        grid = null
        super.onDetached()
    }

    private fun updateChecked() {
        val grid = grid ?: return
        for (i in 0 until grid.childCount) {
            val chip = grid.getChildAt(i) as LightColorChip
            chip.setChecked(chip.color == value)
        }
    }

    class ColorGrid(context: Context, attrs: AttributeSet?) : GridLayout(context, attrs) {
        private var columns = 0

        override fun onViewAdded(child: View) {
            super.onViewAdded(child)
            columns = 0
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val available = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
            val columns = (available / dp(52)).coerceIn(1, 5)
            if (this.columns != columns) {
                this.columns = columns
                columnCount = UNDEFINED
                for (i in 0 until childCount) {
                    getChildAt(i).layoutParams =
                        LayoutParams(spec(i / columns, CENTER), spec(i % columns, CENTER, 1f))
                            .apply {
                                width = dp(48)
                                height = dp(48)
                                setMargins(dp(2), dp(3), dp(2), dp(3))
                            }
                }
                columnCount = columns
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }

        private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    }
}
