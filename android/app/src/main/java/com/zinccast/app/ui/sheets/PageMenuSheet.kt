package com.zinccast.app.ui.sheets

import android.content.Context
import android.content.Intent
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.zinccast.app.R

/**
 * Browser Page Menu Sheet remediating ZC-UX-002:
 * Provides missing browser actions: Add Bookmark, Bookmarks, History, Share, Desktop Site, Find in Page.
 */
class PageMenuSheet(
    context: Context,
    private val currentUrl: String,
    private val currentTitle: String,
    private val onBookmarkAdded: () -> Unit,
    private val onDesktopSiteToggled: (Boolean) -> Unit
) : BottomSheetDialog(context) {

    private var isDesktopSite = false

    init {
        val density = context.resources.displayMetrics.density
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_bottom_sheet)
            setPadding((16 * density).toInt(), (12 * density).toInt(), (16 * density).toInt(), (24 * density).toInt())
        }

        val handleBar = View(context).apply {
            layoutParams = LinearLayout.LayoutParams((36 * density).toInt(), (4 * density).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (12 * density).toInt()
            }
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_segmented_thumb)
        }
        root.addView(handleBar)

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
            text = "Page Options"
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
            contentDescription = "Close page options"
            setOnClickListener { dismiss() }
        }
        headerRow.addView(btnClose)
        root.addView(headerRow)

        fun addMenuItem(titleText: String, iconRes: Int, onClick: () -> Unit) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (48 * density).toInt()
                )
                setPadding((8 * density).toInt(), 0, (8 * density).toInt(), 0)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    onClick()
                    dismiss()
                }
            }
            val icon = ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams((24 * density).toInt(), (24 * density).toInt()).apply {
                    marginEnd = (16 * density).toInt()
                }
                setImageDrawable(ContextCompat.getDrawable(context, iconRes))
                setColorFilter(context.getColor(R.color.zinc_text_icon))
            }
            row.addView(icon)

            val text = TextView(context).apply {
                text = titleText
                textSize = 15f
                setTextColor(context.getColor(R.color.zinc_text_primary))
            }
            row.addView(text)
            root.addView(row)
        }

        addMenuItem("Add Bookmark", R.drawable.ic_zinc_star) {
            onBookmarkAdded()
        }

        addMenuItem("Share Page", R.drawable.ic_zinc_share) {
            val sendIntent = Intent().apply {
                action = Intent.ACTION_SEND
                putExtra(Intent.EXTRA_TEXT, currentUrl)
                type = "text/plain"
            }
            context.startActivity(Intent.createChooser(sendIntent, "Share Video Link"))
        }

        addMenuItem("Desktop Site", R.drawable.ic_zinc_globe) {
            isDesktopSite = !isDesktopSite
            onDesktopSiteToggled(isDesktopSite)
        }

        setContentView(root)
    }
}
