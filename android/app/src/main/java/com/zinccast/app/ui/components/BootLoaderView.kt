package com.zinccast.app.ui.components

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.AttributeSet
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.airbnb.lottie.LottieAnimationView
import com.airbnb.lottie.LottieCompositionFactory
import com.airbnb.lottie.LottieDrawable
import com.zinccast.app.R
import com.zinccast.app.core.Edition
import com.zinccast.app.core.ZincMotion
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.ZType

/**
 * The single branded startup experience (K1–K6, loading-animations/boot-loader.md).
 *
 * Android's own start window already shows the animation, on the same ink and in the same place, so
 * there is no dark screen before it (branding/tools/loader_to_splash.py makes its pictures):
 * - Android 12+: it plays the intro (frames 4–48) while the app is still loading. [followStartWindow]
 *   goes on from the frame it has reached.
 * - Android 11 and older can only show a still picture: the finished mark (frame 48). The loader goes
 *   on with the loop, which starts from that frame.
 * The first frame of this view waits for the animation file ([holdFirstFrame]), so the start window
 * never gives way to an empty screen.
 *
 * Contract:
 * - intro 4–48 → (boot done? outro : loop 48–168) → outro 168–198 → 280 ms fade → [onFinished] once.
 * - Boot done mid-loop: the current loop iteration finishes at 3× speed, then the outro plays.
 * - Failure: stop on the calm frame 48, one line + "Try again". The only text the loader shows.
 * - Reduced motion: static frame 48, then a 220 ms opacity fade.
 * - Broken asset: skip straight to [onFinished]; nobody is trapped.
 * - Not shown at all on warm start (MainActivity hides it before the first frame).
 */
class BootLoaderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    private enum class Phase { IDLE, INTRO, LOOP, OUTRO, FAILED, DONE }

    private val lottie: LottieAnimationView
    private val errorBox: LinearLayout
    private val errorText = Zui.text(context, ZType.BODY, R.color.zinc_on_media)

    private var phase = Phase.IDLE
    private var bootComplete = false
    private var onFinished: (() -> Unit)? = null
    private var onRetry: (() -> Unit)? = null
    private var holdPending = false
    private val reducedHold = Runnable {
        holdPending = false
        if (bootComplete && phase != Phase.FAILED) finish(REDUCED_FADE_MS)
    }

    init {
        setBackgroundColor(context.getColor(R.color.zinc_boot_bg)) // approved dark loader in every theme
        isClickable = true // swallow touches while visible
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = Edition.NAME

        val size = Zui.dp(context, 240)
        lottie = LottieAnimationView(context).apply {
            layoutParams = LayoutParams(size, size, Gravity.CENTER)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setFailureListener { e ->
                Log.e(TAG, "Boot loader asset failed; skipping to the app", e)
                bootComplete = true
                finish(0)
            }
            setAnimation(ASSET)
            repeatCount = 0
        }
        addView(lottie)

        errorBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = GONE
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                val m = Zui.dp(context, 24); setMargins(m, 0, m, Zui.dp(context, 72))
            }
            errorText.gravity = Gravity.CENTER
            errorText.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_ASSERTIVE
            addView(errorText)
            addView(Zui.secondaryButton(context, "Try again", R.drawable.ic_zinc_refresh) {
                errorBox.visibility = GONE
                onRetry?.invoke()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, Zui.dp(context, 48)).apply {
                    topMargin = Zui.dp(context, 16)
                }
            })
        }
        addView(errorBox)
    }

    /** Begin a cold-start boot. [retry] re-runs the critical path after a failure. */
    fun start(finished: () -> Unit, retry: () -> Unit) {
        onFinished = finished
        onRetry = retry
        bootComplete = false
        alpha = 1f
        visibility = VISIBLE
        errorBox.visibility = GONE
        removeCallbacks(reducedHold)
        lottie.removeAllAnimatorListeners()
        lottie.speed = 1f

        if (ZincMotion.reduced(context)) {
            phase = Phase.LOOP
            lottie.setMinAndMaxFrame(0, 198)
            lottie.frame = CALM_FRAME
            holdPending = true
            postDelayed(reducedHold, REDUCED_MIN_MS)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) playIntro(FIRST_FRAME) else playLoop()
    }

    /**
     * Android 12+: the start window has been showing the intro for [elapsedMs] and is about to go.
     * Goes on from the same frame, whatever has already played here unseen behind it. After the intro
     * the start window rests on frame 48, where both the loop and the outro begin. Not called when
     * there was no start window or it had no picture: then the intro plays here from its beginning.
     */
    fun followStartWindow(elapsedMs: Long) {
        if (phase != Phase.INTRO && phase != Phase.LOOP && phase != Phase.OUTRO) return
        if (ZincMotion.reduced(context)) return // a still picture there, the same one here
        val frame = FIRST_FRAME + (elapsedMs * FRAMES_PER_SECOND / 1000).toInt()
        when {
            frame < CALM_FRAME -> playIntro(frame)
            bootComplete -> playOutro()
            else -> playLoop()
        }
    }

    private fun playIntro(from: Int) {
        phase = Phase.INTRO
        lottie.repeatCount = 0
        lottie.setMinAndMaxFrame(from, CALM_FRAME)
        lottie.removeAllAnimatorListeners()
        lottie.addAnimatorListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (phase != Phase.INTRO) return
                if (bootComplete) playOutro() else playLoop()
            }
        })
        lottie.playAnimation()
    }

    private fun playLoop() {
        phase = Phase.LOOP
        lottie.removeAllAnimatorListeners()
        lottie.setMinAndMaxFrame(CALM_FRAME, LOOP_END)
        lottie.repeatCount = LottieDrawable.INFINITE
        lottie.addAnimatorListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (phase == Phase.LOOP && bootComplete) playOutro()
            }
        })
        lottie.playAnimation()
    }

    private fun playOutro() {
        phase = Phase.OUTRO
        lottie.removeAllAnimatorListeners()
        lottie.speed = 1f
        lottie.repeatCount = 0
        lottie.setMinAndMaxFrame(LOOP_END, LAST_FRAME)
        lottie.addAnimatorListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (phase == Phase.OUTRO) finish(FADE_MS)
            }
        })
        lottie.playAnimation()
    }

    /** The boot critical path finished. Idempotent. */
    fun notifyBootSuccess() {
        if (bootComplete || phase == Phase.DONE) return
        bootComplete = true
        when {
            ZincMotion.reduced(context) -> if (!holdPending) finish(REDUCED_FADE_MS)
            phase == Phase.LOOP -> {
                // Finish the current iteration quickly; frame 168 == outro start, so no pop.
                lottie.speed = EXIT_SPEEDUP
                lottie.repeatCount = 0
            }
            // INTRO: its end listener branches to the outro.
            else -> Unit
        }
    }

    fun notifyBootFailed(message: String) {
        phase = Phase.FAILED
        removeCallbacks(reducedHold)
        lottie.removeAllAnimatorListeners()
        lottie.pauseAnimation()
        lottie.setMinAndMaxFrame(0, LAST_FRAME)
        lottie.frame = CALM_FRAME
        errorText.text = message
        errorBox.visibility = VISIBLE
        // The loader may already have been hidden (broken asset skip): the error must still be seen.
        animate().cancel()
        alpha = 1f
        visibility = VISIBLE
    }

    private fun finish(fadeMs: Long) {
        if (phase == Phase.DONE) return
        phase = Phase.DONE
        removeCallbacks(reducedHold)
        lottie.removeAllAnimatorListeners()
        val done = onFinished
        onFinished = null
        animate().alpha(0f).setDuration(fadeMs).setListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                visibility = GONE
                lottie.cancelAnimation()
                done?.invoke()
            }
        }).start()
    }

    /** Warm start: never mount the loader. */
    fun skip() {
        phase = Phase.DONE
        lottie.cancelAnimation()
        visibility = GONE
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (phase != Phase.DONE && lottie.composition == null) holdFirstFrame()
    }

    /** Draws nothing until the animation can be drawn; the start window stays that long. */
    private fun holdFirstFrame() {
        val giveUpAt = SystemClock.uptimeMillis() + LOAD_WAIT_MS
        viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val ready = lottie.composition != null || phase == Phase.DONE || SystemClock.uptimeMillis() > giveUpAt
                if (ready) viewTreeObserver.removeOnPreDrawListener(this)
                return ready
            }
        })
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(reducedHold)
        lottie.removeAllAnimatorListeners()
        lottie.cancelAnimation()
        animate().cancel()
    }

    companion object {
        /** Reads the animation in the background, before the view that shows it exists. */
        fun preload(context: Context) { LottieCompositionFactory.fromAsset(context, ASSET) }

        private const val ASSET = "lottie/zinc-cast-loader.json"
        private const val TAG = "BootLoader"
        private const val FRAMES_PER_SECOND = 60
        /** Where the start window begins (FIRST in loader_to_splash.py): the mark can already be seen. */
        private const val FIRST_FRAME = 4
        private const val CALM_FRAME = 48
        private const val LOAD_WAIT_MS = 1_500L
        private const val LOOP_END = 168
        private const val LAST_FRAME = 198
        private const val EXIT_SPEEDUP = 3f
        private const val FADE_MS = 280L
        private const val REDUCED_FADE_MS = 220L
        private const val REDUCED_MIN_MS = 600L
    }
}
