package com.zinccast.app.ui.screens

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.zinccast.app.R
import com.zinccast.app.model.MediaItem
import com.zinccast.app.model.MediaType
import com.zinccast.app.ui.components.SegmentedControlView

/**
 * Library Screen implementing frames L1–L8 and remediating:
 * - ZC-UX-013: Search/filter bar at top of Library.
 * - ZC-UX-014: Full support for Video, Audio (music), and Playlists.
 * - ZC-UX-025: Neutral secondary color for paused downloads.
 */
class LibraryScreen @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ScrollView(context, attrs, defStyleAttr) {

    private val container: LinearLayout
    private val segmentedControl: SegmentedControlView
    private val editFilter: EditText
    private val itemsContainer: LinearLayout
    private val emptyContainer: LinearLayout

    var onMediaSelected: ((MediaItem) -> Unit)? = null
    var onMediaMenuRequested: ((MediaItem) -> Unit)? = null

    private val allLocalItems = listOf(
        MediaItem("l1", "Big Buck Bunny (1080p)", "MP4 • 158 MB", "http://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4", durationMs = 596000),
        MediaItem("l2", "Tears of Steel (4K Remaster)", "MP4 • 320 MB", "http://commondatastorage.googleapis.com/gtv-videos-bucket/sample/TearsOfSteel.mp4", durationMs = 734000),
        MediaItem("l3", "Sintel (Open Movie)", "MKV • 210 MB", "http://commondatastorage.googleapis.com/gtv-videos-bucket/sample/Sintel.mp4", durationMs = 888000),
        MediaItem("l4", "Ambient Rain Sounds", "OGG • 14 MB", "https://actions.google.com/sounds/v1/water/rain_heavy.ogg", mediaType = MediaType.AUDIO, durationMs = 300000)
    )

    private var currentTabItems: List<MediaItem> = allLocalItems

    init {
        isFillViewport = true
        val density = context.resources.displayMetrics.density

        container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * density).toInt(), (16 * density).toInt(), (16 * density).toInt(), (140 * density).toInt())
        }

        // Header Title (Display 30sp)
        val textTitle = TextView(context).apply {
            text = "Library"
            textSize = 30f
            setTextColor(context.getColor(R.color.zinc_text_primary))
            setPadding(0, 0, 0, (12 * density).toInt())
        }
        container.addView(textTitle)

        // Filter / Search Bar (ZC-UX-013)
        val filterBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_surface_field)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (44 * density).toInt()
            ).apply {
                bottomMargin = (14 * density).toInt()
            }
            setPadding((12 * density).toInt(), 0, (12 * density).toInt(), 0)
        }
        val searchIcon = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((18 * density).toInt(), (18 * density).toInt()).apply {
                marginEnd = (8 * density).toInt()
            }
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_search))
            setColorFilter(context.getColor(R.color.zinc_text_icon))
        }
        filterBar.addView(searchIcon)

        editFilter = EditText(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1.0f)
            background = null
            hint = "Filter media items..."
            setHintTextColor(context.getColor(R.color.zinc_text_secondary))
            setTextColor(context.getColor(R.color.zinc_text_primary))
            textSize = 14f
            isSingleLine = true
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    filterItems(s.toString())
                }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
        }
        filterBar.addView(editFilter)
        container.addView(filterBar)

        // Segmented Control (Local Media · Downloads · Playlists)
        segmentedControl = SegmentedControlView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
            setSegments(listOf("Local Media", "Downloads", "Playlists"), initialIndex = 0)
            onSegmentSelected = { idx -> switchTab(idx) }
        }
        container.addView(segmentedControl)

        // Items Container
        itemsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        container.addView(itemsContainer)

        // Empty State Container (L5)
        emptyContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, (48 * density).toInt(), 0, (48 * density).toInt())
            visibility = View.GONE
        }
        val emptyIcon = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((56 * density).toInt(), (56 * density).toInt()).apply {
                bottomMargin = (12 * density).toInt()
            }
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_folder))
            setColorFilter(context.getColor(R.color.zinc_text_secondary))
        }
        emptyContainer.addView(emptyIcon)

        val emptyText = TextView(context).apply {
            text = "No media files found\nAdd folders or download videos to get started"
            textSize = 14f
            setTextColor(context.getColor(R.color.zinc_text_secondary))
            gravity = Gravity.CENTER
        }
        emptyContainer.addView(emptyText)
        container.addView(emptyContainer)

        addView(container)

        renderItems(allLocalItems)
    }

    private fun switchTab(tabIndex: Int) {
        when (tabIndex) {
            0 -> {
                currentTabItems = allLocalItems
                renderItems(currentTabItems)
            }
            1 -> {
                // Downloads Tab: includes paused downloads with neutral styling (ZC-UX-025)
                currentTabItems = listOf(
                    MediaItem("d1", "Cosmos Documentary Ep 1", "Completed • 450 MB", "http://example.com/d1.mp4"),
                    MediaItem("d2", "Open Source Podcast #42", "Paused (User) • 42 MB", "http://example.com/d2.mp3", mediaType = MediaType.AUDIO)
                )
                renderItems(currentTabItems)
            }
            2 -> {
                // Playlists Tab
                currentTabItems = listOf(
                    MediaItem("p1", "Favorites Reel", "3 items • 42 mins", "http://example.com/p1"),
                    MediaItem("p2", "Cinema Demos", "2 items • 24 mins", "http://example.com/p2")
                )
                renderItems(currentTabItems)
            }
        }
    }

    private fun filterItems(query: String) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            renderItems(currentTabItems)
            return
        }
        val filtered = currentTabItems.filter { it.title.lowercase().contains(q) }
        renderItems(filtered)
    }

    private fun renderItems(items: List<MediaItem>) {
        itemsContainer.removeAllViews()
        val density = context.resources.displayMetrics.density

        if (items.isEmpty()) {
            emptyContainer.visibility = View.VISIBLE
            itemsContainer.visibility = View.GONE
            return
        }
        emptyContainer.visibility = View.GONE
        itemsContainer.visibility = View.VISIBLE

        items.forEach { item ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_surface_card)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (8 * density).toInt()
                    minimumHeight = (64 * density).toInt() // Remediates ZC-UX-005 & ZC-UX-012
                }
                setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (10 * density).toInt())
                isClickable = true
                isFocusable = true
                setOnClickListener { onMediaSelected?.invoke(item) }
            }

            // Thumbnail / Type Well (Remediates ZC-UX-025: neutral color for paused downloads)
            val thumb = ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams((44 * density).toInt(), (44 * density).toInt()).apply {
                    marginEnd = (12 * density).toInt()
                }
                background = ContextCompat.getDrawable(context, R.drawable.zinc_control_well)
                val iconRes = if (item.mediaType == MediaType.AUDIO) R.drawable.ic_zinc_speaker else R.drawable.ic_zinc_play
                setImageDrawable(ContextCompat.getDrawable(context, iconRes))
                val isPaused = item.subtitle?.contains("Paused") == true
                val tintColor = if (isPaused) context.getColor(R.color.zinc_text_secondary) else context.getColor(R.color.zinc_brand_ember)
                setColorFilter(tintColor)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
            }
            row.addView(thumb)

            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
            }
            val title = TextView(context).apply {
                text = item.title
                textSize = 14.5f
                setTextColor(context.getColor(R.color.zinc_text_primary))
                maxLines = 2 // Remediates ZC-UX-030: 2-line title wrapping
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            textCol.addView(title)

            val subtitle = TextView(context).apply {
                text = item.subtitle ?: "Media"
                textSize = 12f
                setTextColor(context.getColor(R.color.zinc_text_secondary))
            }
            textCol.addView(subtitle)
            row.addView(textCol)

            // 3-dot Menu Icon (48dp touch target, ZC-UX-005)
            val btnMenu = ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt())
                setPadding((12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt())
                setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_more))
                setColorFilter(context.getColor(R.color.zinc_text_icon))
                contentDescription = "Options for ${item.title}"
                setOnClickListener { onMediaMenuRequested?.invoke(item) }
            }
            row.addView(btnMenu)

            itemsContainer.addView(row)
        }
    }
}
