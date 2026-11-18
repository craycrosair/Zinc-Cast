package com.zinccast.app.ui.components

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.zinccast.app.R

enum class FeaturedState {
    ACTIVE_CASTING,
    RESUME,
    LIVE_FAVORITE,
    WELCOME,
    CONNECTION_LOST
}

/**
 * Featured Hero Card on the Home screen.
 *
 * Implements the 4 approved/remediated priority states:
 * 1. Active casting
 * 2. Resume unfinished (≤ 48 h)
 * 3. Live IPTV favourite
 * 4. Welcome (first launch, ZC-UX-004)
 * Plus Connection Lost state (H6)
 *
 * Features:
 * - Reflows vertically on narrow screens or large font scaling (ZC-UX-011, ZC-UX-012).
 * - Disambiguates TV vs Phone actions with explicit icons and copy (ZC-UX-024).
 * - Eyebrow is not an aggressive live region (ZC-UX-023).
 */
class FeaturedCardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val containerCard: LinearLayout
    private val textEyebrow: TextView
    private val textTitle: TextView
    private val textSubtitle: TextView
    private val actionsContainer: LinearLayout
    private val btnPrimary: MaterialButton
    private val btnSecondary: MaterialButton

    var onPrimaryClicked: (() -> Unit)? = null
    var onSecondaryClicked: (() -> Unit)? = null

    init {
        val density = context.resources.displayMetrics.density

        containerCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_surface_card)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            setPadding((20 * density).toInt(), (20 * density).toInt(), (20 * density).toInt(), (20 * density).toInt())
        }

        textEyebrow = TextView(context).apply {
            textSize = 12f
            setTextColor(context.getColor(R.color.zinc_brand_ember))
            letterSpacing = 0.05f
            setPadding(0, 0, 0, (6 * density).toInt())
            // Remediates ZC-UX-023: static eyebrow is not a live region
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
        }
        containerCard.addView(textEyebrow)

        textTitle = TextView(context).apply {
            textSize = 24f
            setTextColor(context.getColor(R.color.zinc_text_primary))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, 0, 0, (6 * density).toInt())
        }
        containerCard.addView(textTitle)

        textSubtitle = TextView(context).apply {
            textSize = 14f
            setTextColor(context.getColor(R.color.zinc_text_secondary))
            setPadding(0, 0, 0, (16 * density).toInt())
        }
        containerCard.addView(textSubtitle)

        // Actions Row - Remediates ZC-UX-011 & ZC-UX-012 with dynamic flex reflow
        val config = context.resources.configuration
        val isNarrowOrLargeText = config.screenWidthDp < 360 || config.fontScale > 1.3f

        actionsContainer = LinearLayout(context).apply {
            orientation = if (isNarrowOrLargeText) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        btnPrimary = MaterialButton(context).apply {
            layoutParams = (if (isNarrowOrLargeText) {
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (48 * density).toInt()).apply {
                    bottomMargin = (8 * density).toInt()
                }
            } else {
                LinearLayout.LayoutParams(0, (48 * density).toInt(), 1.0f).apply {
                    marginEnd = (8 * density).toInt()
                }
            }).apply {
                minimumHeight = (48 * density).toInt()
            }
            background = ContextCompat.getDrawable(context, R.drawable.zinc_cta_gradient)
            setTextColor(context.getColor(R.color.zinc_text_on_accent))
            textSize = 14.5f
            isAllCaps = false
            icon = ContextCompat.getDrawable(context, R.drawable.ic_zinc_tv)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            iconPadding = (8 * density).toInt()
            iconTint = ContextCompat.getColorStateList(context, R.color.zinc_text_on_accent)
            setOnClickListener { onPrimaryClicked?.invoke() }
        }
        actionsContainer.addView(btnPrimary)

        btnSecondary = MaterialButton(context).apply {
            layoutParams = (if (isNarrowOrLargeText) {
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (48 * density).toInt())
            } else {
                LinearLayout.LayoutParams(0, (48 * density).toInt(), 1.0f).apply {
                    marginStart = (8 * density).toInt()
                }
            }).apply {
                minimumHeight = (48 * density).toInt()
            }
            background = ContextCompat.getDrawable(context, R.drawable.zinc_btn_secondary)
            setTextColor(context.getColor(R.color.zinc_text_primary))
            textSize = 14.5f
            isAllCaps = false
            icon = ContextCompat.getDrawable(context, R.drawable.ic_zinc_phone)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            iconPadding = (8 * density).toInt()
            iconTint = ContextCompat.getColorStateList(context, R.color.zinc_text_icon)
            setOnClickListener { onSecondaryClicked?.invoke() }
        }
        actionsContainer.addView(btnSecondary)

        containerCard.addView(actionsContainer)
        addView(containerCard)
    }

    fun setState(
        state: FeaturedState,
        title: String? = null,
        subtitle: String? = null,
        tvName: String? = null
    ) {
        when (state) {
            FeaturedState.ACTIVE_CASTING -> {
                textEyebrow.text = "PLAYING ON ${tvName?.uppercase() ?: "LIVING ROOM TV"}"
                textEyebrow.setTextColor(context.getColor(R.color.zinc_brand_ember))
                textTitle.text = title ?: "Tears of Steel"
                textSubtitle.text = subtitle ?: "1080p • 06:12 / 14:48 • Active DLNA Session"
                btnPrimary.text = "Open Remote"
                btnPrimary.icon = ContextCompat.getDrawable(context, R.drawable.ic_zinc_remote)
                btnSecondary.visibility = View.VISIBLE
                btnSecondary.text = "Stop"
                btnSecondary.icon = ContextCompat.getDrawable(context, R.drawable.ic_zinc_stop)
            }
            FeaturedState.RESUME -> {
                textEyebrow.text = "CONTINUE WATCHING"
                textEyebrow.setTextColor(context.getColor(R.color.zinc_brand_ember))
                textTitle.text = title ?: "Big Buck Bunny"
                textSubtitle.text = subtitle ?: "Watched yesterday • 4 min remaining"
                btnPrimary.text = if (tvName != null) "Resume on $tvName" else "Resume on TV"
                btnPrimary.icon = ContextCompat.getDrawable(context, R.drawable.ic_zinc_tv)
                btnSecondary.visibility = View.VISIBLE
                btnSecondary.text = "Play on Phone"
                btnSecondary.icon = ContextCompat.getDrawable(context, R.drawable.ic_zinc_phone)
            }
            FeaturedState.LIVE_FAVORITE -> {
                textEyebrow.text = "LIVE TV • FAVORITE"
                textEyebrow.setTextColor(context.getColor(R.color.zinc_status_live))
                textTitle.text = title ?: "Bloomberg Global News"
                textSubtitle.text = subtitle ?: "Markets Wrap • Next: The Close (18:00)"
                btnPrimary.text = "Watch on TV"
                btnPrimary.icon = ContextCompat.getDrawable(context, R.drawable.ic_zinc_tv)
                btnSecondary.visibility = View.VISIBLE
                btnSecondary.text = "Watch on Phone"
                btnSecondary.icon = ContextCompat.getDrawable(context, R.drawable.ic_zinc_phone)
            }
            FeaturedState.WELCOME -> {
                textEyebrow.text = "ZINC CAST"
                textEyebrow.setTextColor(context.getColor(R.color.zinc_brand_ember))
                textTitle.text = "Your Media, Cast Anywhere"
                textSubtitle.text = "Find a video, then cast it to your TV from the button below. Search above, or add sources in Library and Live."
                btnPrimary.text = "Choose a TV"
                btnPrimary.icon = ContextCompat.getDrawable(context, R.drawable.ic_zinc_tv)
                btnSecondary.visibility = View.GONE
            }
            FeaturedState.CONNECTION_LOST -> {
                textEyebrow.text = "CONNECTION LOST"
                textEyebrow.setTextColor(context.getColor(R.color.zinc_status_warning))
                textTitle.text = title ?: "Playback Stalled"
                textSubtitle.text = "${tvName ?: "TV"} disconnected. Reconnect Wi-Fi or resume locally."
                btnPrimary.text = "Reconnect TV"
                btnPrimary.icon = ContextCompat.getDrawable(context, R.drawable.ic_zinc_refresh)
                btnSecondary.visibility = View.VISIBLE
                btnSecondary.text = "Continue on Phone"
                btnSecondary.icon = ContextCompat.getDrawable(context, R.drawable.ic_zinc_phone)
            }
        }
    }
}
