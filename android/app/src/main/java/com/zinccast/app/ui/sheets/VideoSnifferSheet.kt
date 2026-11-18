package com.zinccast.app.ui.sheets

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.zinccast.app.R
import com.zinccast.app.model.SniffedVideo

/**
 * "Videos Found" Bottom Sheet implementing frame B3.
 *
 * Displays all detected video streams on the current web page, with resolution quality tags,
 * and allows instant casting to the selected TV.
 */
class VideoSnifferSheet(
    context: Context,
    private val videos: List<SniffedVideo>,
    private val onCastSelected: (SniffedVideo) -> Unit
) : BottomSheetDialog(context) {

    init {
        val density = context.resources.displayMetrics.density
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_bottom_sheet)
            setPadding((16 * density).toInt(), (12 * density).toInt(), (16 * density).toInt(), (24 * density).toInt())
        }

        // Handle
        val handleBar = View(context).apply {
            layoutParams = LinearLayout.LayoutParams((36 * density).toInt(), (4 * density).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (12 * density).toInt()
            }
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_segmented_thumb)
        }
        root.addView(handleBar)

        // Header
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
        }
        val title = TextView(context).apply {
            text = "Videos on Page"
            textSize = 20f
            setTextColor(context.getColor(R.color.zinc_text_primary))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
        }
        headerRow.addView(title)

        val btnClose = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt())
            setPadding((12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt())
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_x))
            setColorFilter(context.getColor(R.color.zinc_text_icon))
            contentDescription = "Close videos sheet"
            setOnClickListener { dismiss() }
        }
        headerRow.addView(btnClose)
        root.addView(headerRow)

        // Videos List
        videos.forEach { vid ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_surface_card)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (8 * density).toInt()
                    minimumHeight = (64 * density).toInt()
                }
                setPadding((14 * density).toInt(), (10 * density).toInt(), (14 * density).toInt(), (10 * density).toInt())
            }

            val icon = ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams((40 * density).toInt(), (40 * density).toInt()).apply {
                    marginEnd = (12 * density).toInt()
                }
                background = ContextCompat.getDrawable(context, R.drawable.zinc_control_well)
                setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_play))
                setColorFilter(context.getColor(R.color.zinc_brand_ember))
                scaleType = ImageView.ScaleType.CENTER_INSIDE
            }
            row.addView(icon)

            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
            }
            val vidTitle = TextView(context).apply {
                text = vid.title
                textSize = 14.5f
                setTextColor(context.getColor(R.color.zinc_text_primary))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            textCol.addView(vidTitle)

            val vidQuality = TextView(context).apply {
                text = "${vid.quality} • Direct Stream"
                textSize = 12f
                setTextColor(context.getColor(R.color.zinc_brand_ember))
            }
            textCol.addView(vidQuality)
            row.addView(textCol)

            val btnCastThis = MaterialButton(context).apply {
                text = "Cast"
                textSize = 13f
                isAllCaps = false
                background = ContextCompat.getDrawable(context, R.drawable.zinc_cta_gradient)
                setTextColor(context.getColor(R.color.zinc_text_on_accent))
                setOnClickListener {
                    onCastSelected(vid)
                    dismiss()
                }
            }
            row.addView(btnCastThis)

            root.addView(row)
        }

        setContentView(root)
    }
}
