/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight.preference

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.ImageView
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.airbnb.lottie.LottieAnimationView
import com.android.settingslib.widget.GroupSectionDividerMixin
import java.io.IOException
import org.meizu.awlight.R
import org.meizu.awlight.utils.LightPreferences

class StockPreviewPreference(context: Context) : Preference(context), GroupSectionDividerMixin {
    private var assetPath: String? = null
    private var resumed = false
    private var animation: LottieAnimationView? = null
    private var error: View? = null
    private var background: Drawable? = null
    private val attachment =
        object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                updatePlayback()
            }

            override fun onViewDetachedFromWindow(view: View) {
                (view as LottieAnimationView).pauseAnimation()
            }
        }

    init {
        layoutResource = R.layout.preference_stock_preview
        isSelectable = false
        isPersistent = false
    }

    fun setColorAsset(prefix: String, color: Int) {
        val index = LightPreferences.COLOR_PRESETS.indexOf(color)
        val name = COLORS.getOrElse(index) { "white" }
        setAsset("$prefix$name.json")
    }

    fun setAsset(asset: String) {
        if (assetPath == asset) return
        assetPath = asset
        bindAnimation()
    }

    fun setResumed(resumed: Boolean) {
        this.resumed = resumed
        updatePlayback()
    }

    fun release() {
        unbindAnimation()
        background = null
    }

    private fun unbindAnimation() {
        animation?.apply {
            cancelAnimation()
            removeAllLottieOnCompositionLoadedListener()
            removeOnAttachStateChangeListener(attachment)
            setImageDrawable(null)
            setFailureListener {}
        }
        animation = null
        error = null
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        unbindAnimation()
        val bound = holder.findViewById(R.id.preview_animation) as LottieAnimationView
        animation = bound
        bound.addOnAttachStateChangeListener(attachment)
        error = holder.findViewById(R.id.preview_error)
        val image = holder.findViewById(R.id.preview_background) as ImageView
        if (background == null) {
            background =
                try {
                    context.assets.open("preview/breathe_light_anim_bg.jpg").use {
                        Drawable.createFromStream(it, null)
                    }
                } catch (_: IOException) {
                    null
                }
        }
        image.setImageDrawable(background)
        bound.repeatCount = ValueAnimator.INFINITE
        bound.addLottieOnCompositionLoadedListener { if (animation === bound) updatePlayback() }
        bound.setFailureListener { if (animation === bound) error?.visibility = View.VISIBLE }
        bindAnimation()
    }

    private fun bindAnimation() {
        val animation = animation ?: return
        val asset = assetPath ?: return
        animation.pauseAnimation()
        error?.visibility = if (background == null) View.VISIBLE else View.GONE
        animation.setAnimation(asset)
        updatePlayback()
    }

    private fun updatePlayback() {
        val animation = animation ?: return
        if (animation.composition == null) return
        if (resumed && animation.isAttachedToWindow && ValueAnimator.areAnimatorsEnabled()) {
            if (!animation.isAnimating) animation.resumeAnimation()
        } else {
            animation.pauseAnimation()
            if (!ValueAnimator.areAnimatorsEnabled()) animation.progress = 0.25f
        }
    }

    companion object {
        // Same order as LightPreferences.COLOR_PRESETS.
        private val COLORS =
            arrayOf(
                "white",
                "red",
                "green",
                "blue",
                "orange",
                "yellow",
                "pink",
                "lime_green",
                "cyan",
                "purple",
            )
    }
}
