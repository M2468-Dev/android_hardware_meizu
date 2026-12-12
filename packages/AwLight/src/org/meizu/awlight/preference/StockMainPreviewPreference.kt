/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.meizu.awlight.preference

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.SurfaceTexture
import android.graphics.drawable.Drawable
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.ImageView
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.android.settingslib.widget.GroupSectionDividerMixin
import java.io.IOException
import org.meizu.awlight.R

class StockMainPreviewPreference(context: Context) : Preference(context), GroupSectionDividerMixin {
    private var texture: TextureView? = null
    private var lastFrame: ImageView? = null
    private var ring: ImageView? = null
    private var error: View? = null
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var breathe: AnimatorSet? = null
    private var resumed = false
    private var haloEnabled = false
    private var completed = false
    private val attachment =
        object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                if (view === texture) updatePlayback()
            }

            override fun onViewDetachedFromWindow(view: View) {
                if (view === texture) {
                    stopPlayer()
                    stopBreathing()
                }
            }
        }

    init {
        layoutResource = R.layout.preference_stock_main_preview
        isSelectable = false
        isPersistent = false
    }

    fun setResumed(resumed: Boolean) {
        this.resumed = resumed
        updatePlayback()
    }

    fun setHaloEnabled(enabled: Boolean) {
        if (haloEnabled == enabled) return
        haloEnabled = enabled
        updatePlayback()
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        release()
        completed = false
        error = holder.findViewById(R.id.main_preview_error)
        error?.visibility = View.GONE
        val first = holder.findViewById(R.id.main_preview_first) as ImageView
        val last = holder.findViewById(R.id.main_preview_last) as ImageView
        val halo = holder.findViewById(R.id.main_preview_ring) as ImageView
        lastFrame = last
        ring = halo
        loadImage(first, "light_anim_frame_0.jpg")
        loadImage(last, "light_anim_frame_1.jpg")
        loadImage(halo, "light_breathe_ring.png")
        last.visibility = View.INVISIBLE
        halo.visibility = View.INVISIBLE
        val bound = holder.findViewById(R.id.main_preview_video) as TextureView
        texture = bound
        bound.alpha = 0f
        bound.isOpaque = false
        bound.addOnAttachStateChangeListener(attachment)
        bound.surfaceTextureListener =
            object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(
                    surface: SurfaceTexture,
                    width: Int,
                    height: Int,
                ) {
                    if (texture === bound) updatePlayback()
                }

                override fun onSurfaceTextureSizeChanged(
                    surface: SurfaceTexture,
                    width: Int,
                    height: Int,
                ) {}

                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                    if (texture === bound) {
                        stopPlayer()
                        stopBreathing()
                    }
                    return true
                }

                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
            }
        updatePlayback()
    }

    private fun loadImage(image: ImageView, name: String) {
        try {
            context.assets.open("preview/$name").use {
                val drawable = Drawable.createFromStream(it, null)
                image.setImageDrawable(drawable)
                if (drawable == null) error?.visibility = View.VISIBLE
            }
        } catch (_: IOException) {
            error?.visibility = View.VISIBLE
        }
    }

    private fun updatePlayback() {
        val texture = texture ?: return
        if (!resumed || !texture.isAttachedToWindow) {
            stopPlayer()
            stopBreathing()
            return
        }
        if (!ValueAnimator.areAnimatorsEnabled()) {
            completed = true
            stopPlayer()
        }
        if (completed) {
            showLastFrame()
        } else if (player == null && texture.isAvailable) {
            startVideo(texture)
        }
    }

    private fun startVideo(bound: TextureView) {
        try {
            context.assets.openFd("preview/light_anim.mp4").use { asset ->
                val video = MediaPlayer()
                player = video
                surface = Surface(bound.surfaceTexture)
                video.setSurface(surface)
                video.setDataSource(asset.fileDescriptor, asset.startOffset, asset.length)
                video.setVolume(0f, 0f)
                video.setOnPreparedListener { prepared ->
                    if (player === prepared && resumed && texture?.isAttachedToWindow == true) {
                        prepared.start()
                    }
                }
                video.setOnInfoListener { playing, what, _ ->
                    if (
                        player === playing && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START
                    ) {
                        texture?.alpha = 1f
                    }
                    false
                }
                video.setOnCompletionListener { finished ->
                    if (player === finished) {
                        completed = true
                        stopPlayer()
                        updatePlayback()
                    }
                }
                video.setOnErrorListener { failed, _, _ ->
                    if (player === failed) failVideo()
                    true
                }
                video.prepareAsync()
            }
        } catch (_: IOException) {
            failVideo()
        } catch (_: RuntimeException) {
            failVideo()
        }
    }

    private fun failVideo() {
        completed = true
        stopPlayer()
        error?.visibility = View.VISIBLE
        updatePlayback()
    }

    private fun showLastFrame() {
        lastFrame?.visibility = View.VISIBLE
        val ring = ring ?: return
        if (!haloEnabled) {
            stopBreathing()
            ring.visibility = View.INVISIBLE
        } else if (!ValueAnimator.areAnimatorsEnabled()) {
            stopBreathing()
            ring.visibility = View.VISIBLE
            ring.alpha = 1f
        } else if (breathe == null) {
            ring.visibility = View.VISIBLE
            val animator = AnimatorSet()
            breathe = animator
            animator.playSequentially(
                fade(0f, 1f, 1650),
                fade(1f, 1f, 500),
                fade(1f, 0f, 1650),
                fade(0f, 0f, 500),
            )
            animator.addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (
                            breathe === animation &&
                                resumed &&
                                haloEnabled &&
                                texture?.isAttachedToWindow == true &&
                                ValueAnimator.areAnimatorsEnabled()
                        ) {
                            animator.start()
                        }
                    }
                }
            )
            animator.start()
        }
    }

    private fun fade(from: Float, to: Float, durationMs: Long): ObjectAnimator =
        ObjectAnimator.ofFloat(ring, View.ALPHA, from, to).apply {
            duration = durationMs
            interpolator = PathInterpolator(0.33f, 0f, 0.67f, 1f)
        }

    private fun stopPlayer() {
        val video = player
        player = null
        video?.release()
        surface?.release()
        surface = null
        texture?.alpha = 0f
    }

    private fun stopBreathing() {
        val animator = breathe
        breathe = null
        animator?.cancel()
    }

    fun release() {
        stopPlayer()
        stopBreathing()
        texture?.removeOnAttachStateChangeListener(attachment)
        texture?.surfaceTextureListener = null
        texture = null
        lastFrame = null
        ring = null
        error = null
    }
}
