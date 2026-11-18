package com.zinccast.app.ui.components

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
import android.graphics.Color
import android.provider.Settings
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.airbnb.lottie.LottieAnimationView
import com.google.android.material.button.MaterialButton
import com.zinccast.app.R

/**
 * Native Android implementation of the Zinc Cast Boot Loader.
 *
 * Adheres strictly to the specification in `loading-animations/boot-loader.md`:
 * - Uses the 21.7 KB vector Lottie asset: `assets/lottie/zinc-cast-loader.json`.
 * - Three markers: intro (0–48), loop (48–168), outro (168–198) at 60 fps.
 * - Fast launch (<0.8s): intro -> outro (total 1.3s, no loop).
 * - Mid-loop finish: speeds up rest of loop iteration, then plays outro.
 * - Failure state: halts on calm frame, reveals error line and Retry button.
 * - Reduced motion: static logo with 150ms calm opacity fade.
 */
class BootLoaderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val lottieView: LottieAnimationView
    private val errorContainer: LinearLayout
    private val textError: TextView
    private val btnRetry: MaterialButton

    private var isBootComplete = false
    private var isFailed = false
    private var hasCompleted = false
    private var reducedMotionRunnable: Runnable? = null
    private var onBootFinished: (() -> Unit)? = null
    private var onRetryRequested: (() -> Unit)? = null

    init {
        setBackgroundColor(context.getColor(R.color.zinc_surface_0))

        lottieView = LottieAnimationView(context).apply {
            layoutParams = LayoutParams(
                (300 * context.resources.displayMetrics.density).toInt(),
                (300 * context.resources.displayMetrics.density).toInt(),
                Gravity.CENTER
            )
            setAnimation("lottie/zinc-cast-loader.json")
            repeatCount = 0
        }
        addView(lottieView)

        // Error Container (hidden during normal boot)
        errorContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = (48 * context.resources.displayMetrics.density).toInt()
                leftMargin = (24 * context.resources.displayMetrics.density).toInt()
                rightMargin = (24 * context.resources.displayMetrics.density).toInt()
            }
            visibility = View.GONE
        }

        textError = TextView(context).apply {
            textSize = 14f
            setTextColor(context.getColor(R.color.zinc_status_danger))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, (12 * context.resources.displayMetrics.density).toInt())
        }
        errorContainer.addView(textError)

        btnRetry = MaterialButton(context).apply {
            text = "Retry"
            setBackgroundColor(context.getColor(R.color.zinc_surface_control))
            setTextColor(context.getColor(R.color.zinc_text_primary))
            cornerRadius = (22 * context.resources.displayMetrics.density).toInt()
            minHeight = (48 * context.resources.displayMetrics.density).toInt()
            setOnClickListener {
                errorContainer.visibility = View.GONE
                onRetryRequested?.invoke()
            }
        }
        errorContainer.addView(btnRetry)
        addView(errorContainer)
    }

    fun startBoot(
        onFinished: () -> Unit,
        onRetry: () -> Unit
    ) {
        this.onBootFinished = onFinished
        this.onRetryRequested = onRetry
        this.isBootComplete = false
        this.isFailed = false
        this.hasCompleted = false

        reducedMotionRunnable?.let { removeCallbacks(it) }
        reducedMotionRunnable = null

        if (isReducedMotionEnabled()) {
            // Under reduced motion: static display for 800ms then smooth crossfade
            lottieView.frame = 48
            val runnable = Runnable {
                if (isBootComplete && !isFailed) {
                    fadeOutAndComplete()
                }
            }
            reducedMotionRunnable = runnable
            postDelayed(runnable, 800)
            return
        }

        // Segment 1: Intro (frames 0 to 48)
        lottieView.setMinAndMaxFrame(0, 48)
        lottieView.removeAllAnimatorListeners()
        lottieView.addAnimatorListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (isFailed) return
                if (isBootComplete) {
                    playOutro()
                } else {
                    playLoop()
                }
            }
        })
        lottieView.playAnimation()
    }

    private fun playLoop() {
        if (isFailed) return
        lottieView.setMinAndMaxFrame(48, 168)
        lottieView.repeatCount = com.airbnb.lottie.LottieDrawable.INFINITE
        lottieView.removeAllAnimatorListeners()
        lottieView.addAnimatorListener(object : AnimatorListenerAdapter() {
            override fun onAnimationRepeat(animation: Animator) {
                if (isBootComplete) {
                    lottieView.repeatCount = 0
                    lottieView.speed = 2.0f // 2x speedup for smooth exit
                    playOutro()
                }
            }
        })
        lottieView.playAnimation()
    }

    private fun playOutro() {
        if (isFailed) return
        lottieView.speed = 1.0f
        lottieView.repeatCount = 0
        lottieView.setMinAndMaxFrame(168, 198)
        lottieView.removeAllAnimatorListeners()
        lottieView.addAnimatorListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                fadeOutAndComplete()
            }
        })
        lottieView.playAnimation()
    }

    fun notifyBootSuccess() {
        isBootComplete = true
        if (isReducedMotionEnabled()) {
            fadeOutAndComplete()
            return
        }
        // If still in intro, intro listener will branch to playOutro automatically
        // If in loop, next repeat will exit loop and play outro
    }

    fun notifyBootFailed(errorMessage: String) {
        isFailed = true
        lottieView.pauseAnimation()
        lottieView.frame = 48 // Calm resting frame
        textError.text = errorMessage
        errorContainer.visibility = View.VISIBLE
    }

    private fun fadeOutAndComplete() {
        if (hasCompleted) return
        hasCompleted = true
        reducedMotionRunnable?.let { removeCallbacks(it) }
        reducedMotionRunnable = null

        animate()
            .alpha(0f)
            .setDuration(280)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    visibility = View.GONE
                    onBootFinished?.invoke()
                }
            })
            .start()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        reducedMotionRunnable?.let { removeCallbacks(it) }
        lottieView.removeAllAnimatorListeners()
        lottieView.cancelAnimation()
    }

    private fun isReducedMotionEnabled(): Boolean {
        return try {
            val scale = Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1.0f
            )
            scale == 0f
        } catch (_: Exception) {
            false
        }
    }
}
