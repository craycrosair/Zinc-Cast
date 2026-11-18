package com.zinccast.app.ui.screens

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.chip.Chip
import com.zinccast.app.R
import com.zinccast.app.model.MediaItem
import com.zinccast.app.model.MediaType
import com.zinccast.app.ui.components.FeaturedCardView
import com.zinccast.app.ui.components.FeaturedState
import com.zinccast.app.ui.components.SmartSearchView
import com.zinccast.core.PlaybackState
import com.zinccast.core.PlaybackStatus
import com.zinccast.core.Renderer

/**
 * Zinc Cast Home Screen implementing the approved personal media hub (Decision #1, #6, #7).
 *
 * Implements:
 * - Standalone header logo (40dp) with accessible name "Zinc Cast" and no slogan (Decision #10).
 * - Settings gear on Home (Decision #4).
 * - Priority-slotted Featured Media Card.
 * - Continue watching horizontal reel.
 * - Source exploration chips mapped to real actions (ZC-UX-028).
 */
class HomeScreen @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ScrollView(context, attrs, defStyleAttr) {

    private val container: LinearLayout
    private val smartSearch: SmartSearchView
    private val featuredCard: FeaturedCardView
    private val continueWatchingContainer: LinearLayout
    private val chipsContainer: LinearLayout

    var onOpenSettings: (() -> Unit)? = null
    var onOpenDeviceDiscovery: (() -> Unit)? = null
    var onCastMedia: ((String, String) -> Unit)? = null
    var onPlayLocalMedia: ((String, String) -> Unit)? = null
    var onNavigateToLive: (() -> Unit)? = null
    var onNavigateToLibrary: (() -> Unit)? = null
    var onOpenBrowserUrl: ((String) -> Unit)? = null
    var onOpenRemote: (() -> Unit)? = null

    private var currentRenderer: Renderer? = null
    private var currentStatus: PlaybackStatus? = null

    init {
        isFillViewport = true
        val density = context.resources.displayMetrics.density

        container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * density).toInt(), (12 * density).toInt(), (16 * density).toInt(), (140 * density).toInt())
        }

        // --- 1. App Header ---
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (48 * density).toInt()
            ).apply {
                bottomMargin = (12 * density).toInt()
            }
        }

        // Standalone Logo Mark (Decision #10)
        val logoMark = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((40 * density).toInt(), (40 * density).toInt())
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.zinc_mark_256))
            contentDescription = "Zinc Cast" // Accessible name
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        header.addView(logoMark)

        // Spacer
        val spacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1.0f)
        }
        header.addView(spacer)

        // Settings Gear Icon (48dp touch target)
        val btnSettings = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt())
            setPadding((12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt())
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_gear))
            setColorFilter(context.getColor(R.color.zinc_text_icon))
            contentDescription = "Open Settings"
            setOnClickListener { onOpenSettings?.invoke() }
        }
        header.addView(btnSettings)
        container.addView(header)

        // --- 2. Smart Search Field ---
        smartSearch = SmartSearchView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (20 * density).toInt()
            }
            onSearchSubmitted = { query -> onOpenBrowserUrl?.invoke(query) }
            onCastUrlRequested = { url -> onCastMedia?.invoke(url, "Web Stream") }
        }
        container.addView(smartSearch)

        // --- 3. Featured Hero Card ---
        featuredCard = FeaturedCardView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (24 * density).toInt()
            }
            onPrimaryClicked = {
                val status = currentStatus
                if (status != null && status.state == PlaybackState.PLAYING) {
                    onOpenRemote?.invoke()
                } else if (currentRenderer == null) {
                    onOpenDeviceDiscovery?.invoke()
                } else {
                    onCastMedia?.invoke(
                        "http://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4",
                        "Big Buck Bunny"
                    )
                }
            }
            onSecondaryClicked = {
                onPlayLocalMedia?.invoke(
                    "http://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4",
                    "Big Buck Bunny"
                )
            }
        }
        container.addView(featuredCard)

        // --- 4. Section: Continue Watching ---
        val textSectionTitle = TextView(context).apply {
            text = "Continue watching"
            textSize = 19f
            setTextColor(context.getColor(R.color.zinc_text_primary))
            setPadding(0, 0, 0, (12 * density).toInt())
        }
        container.addView(textSectionTitle)

        val horizontalScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (24 * density).toInt()
            }
        }

        continueWatchingContainer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        setupSampleMediaCards()
        horizontalScroll.addView(continueWatchingContainer)
        container.addView(horizontalScroll)

        // --- 5. Section: Explore Sources (ZC-UX-028) ---
        val textSourcesTitle = TextView(context).apply {
            text = "Explore sources"
            textSize = 19f
            setTextColor(context.getColor(R.color.zinc_text_primary))
            setPadding(0, 0, 0, (12 * density).toInt())
        }
        container.addView(textSourcesTitle)

        chipsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        setupSourceChips()
        container.addView(chipsContainer)

        addView(container)

        // Initialize with default state
        featuredCard.setState(FeaturedState.WELCOME)
    }

    private fun setupSampleMediaCards() {
        val density = context.resources.displayMetrics.density
        val samples = listOf(
            MediaItem("s1", "Big Buck Bunny", "8 min left", "http://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4"),
            MediaItem("s2", "Tears of Steel", "Watched yesterday", "http://commondatastorage.googleapis.com/gtv-videos-bucket/sample/TearsOfSteel.mp4"),
            MediaItem("s3", "Sintel", "12 min left", "http://commondatastorage.googleapis.com/gtv-videos-bucket/sample/Sintel.mp4")
        )

        samples.forEach { item ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_surface_card)
                layoutParams = LinearLayout.LayoutParams((180 * density).toInt(), (140 * density).toInt()).apply {
                    marginEnd = (12 * density).toInt()
                }
                setPadding((12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt())
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    onCastMedia?.invoke(item.url, item.title)
                }
            }

            val thumbWell = ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (70 * density).toInt()
                )
                background = ContextCompat.getDrawable(context, R.drawable.zinc_control_well)
                setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_play))
                setColorFilter(context.getColor(R.color.zinc_brand_ember))
                scaleType = ImageView.ScaleType.CENTER_INSIDE
            }
            card.addView(thumbWell)

            val title = TextView(context).apply {
                text = item.title
                textSize = 14f
                setTextColor(context.getColor(R.color.zinc_text_primary))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, (6 * density).toInt(), 0, 0)
            }
            card.addView(title)

            val subtitle = TextView(context).apply {
                text = item.subtitle ?: "Media"
                textSize = 12f
                setTextColor(context.getColor(R.color.zinc_text_secondary))
            }
            card.addView(subtitle)

            continueWatchingContainer.addView(card)
        }
    }

    private fun setupSourceChips() {
        val density = context.resources.displayMetrics.density

        fun addChip(label: String, iconRes: Int, onClick: () -> Unit) {
            val chip = TextView(context).apply {
                text = label
                textSize = 13.5f
                setTextColor(context.getColor(R.color.zinc_text_primary))
                background = ContextCompat.getDrawable(context, R.drawable.zinc_btn_secondary)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    (44 * density).toInt()
                ).apply {
                    marginEnd = (8 * density).toInt()
                    minimumHeight = (48 * density).toInt()
                }
                gravity = Gravity.CENTER
                setPadding((14 * density).toInt(), 0, (14 * density).toInt(), 0)
                setOnClickListener { onClick() }
            }
            chipsContainer.addView(chip)
        }

        addChip("Web Videos", R.drawable.ic_zinc_browser) {
            onOpenBrowserUrl?.invoke("https://www.youtube.com")
        }
        addChip("Local Media", R.drawable.ic_zinc_folder) {
            onNavigateToLibrary?.invoke()
        }
        addChip("Live IPTV", R.drawable.ic_zinc_live) {
            onNavigateToLive?.invoke()
        }
    }

    fun updateState(renderer: Renderer?, status: PlaybackStatus?) {
        this.currentRenderer = renderer
        this.currentStatus = status

        if (status != null && status.state == PlaybackState.PLAYING) {
            featuredCard.setState(
                FeaturedState.ACTIVE_CASTING,
                title = status.mediaTitle ?: "Streaming Media",
                subtitle = "Playing on ${renderer?.name ?: "TV"}",
                tvName = renderer?.name
            )
        } else if (renderer != null) {
            featuredCard.setState(
                FeaturedState.RESUME,
                title = "Big Buck Bunny",
                subtitle = "Ready to cast to ${renderer.name}",
                tvName = renderer.name
            )
        } else {
            featuredCard.setState(FeaturedState.WELCOME)
        }
    }
}
