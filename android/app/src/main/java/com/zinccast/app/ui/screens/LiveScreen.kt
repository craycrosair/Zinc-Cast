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
import com.google.android.material.button.MaterialButton
import com.zinccast.app.R
import com.zinccast.app.model.LiveChannel
import com.zinccast.app.ui.components.SegmentedControlView

/**
 * Live TV Screen implementing frames V1–V7 and remediating:
 * - ZC-UX-006: Disambiguated field labels for M3U Playlist vs XMLTV EPG Guide.
 * - ZC-UX-026: Helpful inline validation copy instead of silent disabled state.
 * - ZC-UX-031: Clear "Live TV" title and semantics.
 */
class LiveScreen @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ScrollView(context, attrs, defStyleAttr) {

    private val container: LinearLayout
    private val segmentedControl: SegmentedControlView
    private val editFilter: EditText
    private val channelsContainer: LinearLayout

    private val emptyOnboardingCard: LinearLayout
    private val editM3uUrl: EditText
    private val editEpgUrl: EditText
    private val textValidationMsg: TextView
    private val btnAddPlaylist: MaterialButton

    var onChannelSelected: ((LiveChannel) -> Unit)? = null

    private val sampleChannels = mutableListOf(
        LiveChannel("c1", "Bloomberg TV Global", "https://actions.google.com/sounds/v1/water/rain_heavy.ogg", currentProgram = "Markets Wrap Live", nextProgram = "The Close (18:00)", isFavorite = true),
        LiveChannel("c2", "NASA TV HD", "https://actions.google.com/sounds/v1/water/rain_heavy.ogg", currentProgram = "ISS Live Stream", nextProgram = "Space Station Science"),
        LiveChannel("c3", "France 24 English", "https://actions.google.com/sounds/v1/water/rain_heavy.ogg", currentProgram = "International News", nextProgram = "World Business")
    )

    init {
        isFillViewport = true
        val density = context.resources.displayMetrics.density

        container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * density).toInt(), (16 * density).toInt(), (16 * density).toInt(), (140 * density).toInt())
        }

        // Header Title (Display 30sp) - Remediates ZC-UX-031
        val textTitle = TextView(context).apply {
            text = "Live TV"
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
            hint = "Search channels or guide..."
            setHintTextColor(context.getColor(R.color.zinc_text_secondary))
            setTextColor(context.getColor(R.color.zinc_text_primary))
            textSize = 14f
            isSingleLine = true
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    filterChannels(s.toString())
                }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
        }
        filterBar.addView(editFilter)
        container.addView(filterBar)

        // Segmented Control (Channels · Guide · Playlists)
        segmentedControl = SegmentedControlView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
            setSegments(listOf("Channels", "Guide", "Playlists"), initialIndex = 0)
            onSegmentSelected = { idx ->
                when (idx) {
                    0 -> {
                        channelsContainer.visibility = View.VISIBLE
                        emptyOnboardingCard.visibility = View.GONE
                        filterChannels(editFilter.text.toString())
                    }
                    1 -> {
                        channelsContainer.visibility = View.VISIBLE
                        emptyOnboardingCard.visibility = View.GONE
                        renderGuide()
                    }
                    2 -> {
                        channelsContainer.visibility = View.GONE
                        emptyOnboardingCard.visibility = View.VISIBLE
                    }
                }
            }
        }
        container.addView(segmentedControl)

        // Channel List Container
        channelsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        container.addView(channelsContainer)

        // --- Empty Onboarding Card (V1) ---
        emptyOnboardingCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_surface_card)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (16 * density).toInt()
            }
            setPadding((20 * density).toInt(), (20 * density).toInt(), (20 * density).toInt(), (20 * density).toInt())
            visibility = View.GONE
        }

        val cardTitle = TextView(context).apply {
            text = "Add an IPTV Playlist"
            textSize = 18f
            setTextColor(context.getColor(R.color.zinc_text_primary))
            setPadding(0, 0, 0, (8 * density).toInt())
        }
        emptyOnboardingCard.addView(cardTitle)

        val cardDesc = TextView(context).apply {
            text = "Enter your M3U / M3U8 streaming playlist URL and optional XMLTV guide URL to watch live channels."
            textSize = 13.5f
            setTextColor(context.getColor(R.color.zinc_text_secondary))
            setPadding(0, 0, 0, (16 * density).toInt())
        }
        emptyOnboardingCard.addView(cardDesc)

        // Field 1: M3U Playlist (ZC-UX-006: explicit unique label)
        val lblM3u = TextView(context).apply {
            text = "IPTV Playlist URL (M3U or M3U8)"
            textSize = 12.5f
            setTextColor(context.getColor(R.color.zinc_brand_ember))
            setPadding(0, 0, 0, (4 * density).toInt())
        }
        emptyOnboardingCard.addView(lblM3u)

        editM3uUrl = EditText(context).apply {
            hint = "https://example.com/playlist.m3u"
            setHintTextColor(context.getColor(R.color.zinc_text_secondary))
            setTextColor(context.getColor(R.color.zinc_text_primary))
            textSize = 14f
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_surface_field)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (48 * density).toInt()
            ).apply {
                bottomMargin = (12 * density).toInt()
            }
            setPadding((12 * density).toInt(), 0, (12 * density).toInt(), 0)
        }
        emptyOnboardingCard.addView(editM3uUrl)

        // Field 2: EPG Guide (ZC-UX-006: explicit unique label)
        val lblEpg = TextView(context).apply {
            text = "Electronic Program Guide URL (Optional XMLTV)"
            textSize = 12.5f
            setTextColor(context.getColor(R.color.zinc_text_secondary))
            setPadding(0, 0, 0, (4 * density).toInt())
        }
        emptyOnboardingCard.addView(lblEpg)

        editEpgUrl = EditText(context).apply {
            hint = "https://example.com/epg.xml"
            setHintTextColor(context.getColor(R.color.zinc_text_secondary))
            setTextColor(context.getColor(R.color.zinc_text_primary))
            textSize = 14f
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_surface_field)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (48 * density).toInt()
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
            setPadding((12 * density).toInt(), 0, (12 * density).toInt(), 0)
        }
        emptyOnboardingCard.addView(editEpgUrl)

        // Validation Helper Line (ZC-UX-026)
        textValidationMsg = TextView(context).apply {
            text = "Enter a valid HTTP or HTTPS M3U playlist URL"
            textSize = 12f
            setTextColor(context.getColor(R.color.zinc_text_tertiary))
            setPadding(0, 0, 0, (12 * density).toInt())
        }
        emptyOnboardingCard.addView(textValidationMsg)

        btnAddPlaylist = MaterialButton(context).apply {
            text = "Add Playlist"
            textSize = 14.5f
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (48 * density).toInt()
            ).apply {
                minimumHeight = (48 * density).toInt()
            }
            background = ContextCompat.getDrawable(context, R.drawable.zinc_cta_gradient)
            setTextColor(context.getColor(R.color.zinc_text_on_accent))
            setOnClickListener {
                val url = editM3uUrl.text.toString().trim()
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    val newChannel = LiveChannel(
                        id = "user_${System.currentTimeMillis()}",
                        name = "Custom IPTV Stream",
                        streamUrl = url,
                        currentProgram = "Direct M3U Stream",
                        nextProgram = null
                    )
                    sampleChannels.add(0, newChannel)
                    emptyOnboardingCard.visibility = View.GONE
                    channelsContainer.visibility = View.VISIBLE
                    segmentedControl.selectIndex(0)
                    renderChannels(sampleChannels)
                    editM3uUrl.setText("")
                    editEpgUrl.setText("")
                } else {
                    textValidationMsg.text = "Please enter a valid HTTP or HTTPS URL starting with http:// or https://"
                    textValidationMsg.setTextColor(context.getColor(R.color.zinc_status_danger))
                }
            }
        }
        emptyOnboardingCard.addView(btnAddPlaylist)
        container.addView(emptyOnboardingCard)

        addView(container)

        // Render initial channels
        renderChannels(sampleChannels)
    }

    private fun filterChannels(query: String) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            renderChannels(sampleChannels)
            return
        }
        val filtered = sampleChannels.filter {
            it.name.lowercase().contains(q) ||
            (it.currentProgram?.lowercase()?.contains(q) == true) ||
            (it.nextProgram?.lowercase()?.contains(q) == true)
        }
        renderChannels(filtered)
    }

    private fun renderGuide() {
        renderChannels(sampleChannels)
    }

    private fun renderChannels(channels: List<LiveChannel>) {
        channelsContainer.removeAllViews()
        val density = context.resources.displayMetrics.density

        channels.forEach { ch ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_surface_card)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (8 * density).toInt()
                    minimumHeight = (68 * density).toInt()
                }
                setPadding((14 * density).toInt(), (10 * density).toInt(), (14 * density).toInt(), (10 * density).toInt())
                isClickable = true
                isFocusable = true
                setOnClickListener { onChannelSelected?.invoke(ch) }
            }

            // Live TV Icon Well
            val well = ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams((44 * density).toInt(), (44 * density).toInt()).apply {
                    marginEnd = (12 * density).toInt()
                }
                background = ContextCompat.getDrawable(context, R.drawable.zinc_control_well)
                setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_live))
                setColorFilter(context.getColor(R.color.zinc_status_live))
                scaleType = ImageView.ScaleType.CENTER_INSIDE
            }
            row.addView(well)

            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
            }

            val titleRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val title = TextView(context).apply {
                text = ch.name
                textSize = 15f
                setTextColor(context.getColor(R.color.zinc_text_primary))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
            }
            titleRow.addView(title)

            // LIVE Pill Badge
            val liveBadge = TextView(context).apply {
                text = "LIVE"
                textSize = 10f
                isAllCaps = true
                setTextColor(context.getColor(R.color.zinc_text_on_accent))
                background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_tag_live)
                setPadding((6 * density).toInt(), (2 * density).toInt(), (6 * density).toInt(), (2 * density).toInt())
            }
            titleRow.addView(liveBadge)
            textCol.addView(titleRow)

            val prog = TextView(context).apply {
                text = ch.currentProgram ?: "Live Broadcast"
                textSize = 13f
                setTextColor(context.getColor(R.color.zinc_text_secondary))
            }
            textCol.addView(prog)

            if (ch.nextProgram != null) {
                val next = TextView(context).apply {
                    text = "Next: ${ch.nextProgram}"
                    textSize = 11.5f
                    setTextColor(context.getColor(R.color.zinc_text_tertiary))
                }
                textCol.addView(next)
            }

            row.addView(textCol)
            channelsContainer.addView(row)
        }
    }
}
