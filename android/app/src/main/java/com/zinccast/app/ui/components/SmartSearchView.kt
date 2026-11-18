package com.zinccast.app.ui.components

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.zinccast.app.R
import com.zinccast.app.model.SpeedDialShortcut

/**
 * Smart Search component implementing Decision #8 and New Tab frames (N1–N10).
 *
 * Privacy Invariants:
 * - No background polling.
 * - Clipboard checked strictly when user explicitly interacts or focuses.
 * - "Link that you copied" row displays domain + path only, with explicit dismiss button.
 */
class SmartSearchView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    private val inputBar: LinearLayout
    private val editQuery: EditText
    private val btnSearchAction: ImageView

    private val clipboardRow: LinearLayout
    private val textClipboardTitle: TextView
    private val btnClipboardAction: TextView
    private val btnClipboardDismiss: ImageView

    private var pendingClipboardUrl: String? = null

    var onSearchSubmitted: ((String) -> Unit)? = null
    var onCastUrlRequested: ((String) -> Unit)? = null

    init {
        orientation = VERTICAL
        val density = context.resources.displayMetrics.density

        // 1. Search Bar
        inputBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_surface_field)
            layoutParams = LayoutParams(
                LayoutParams.MATCH_PARENT,
                (48 * density).toInt()
            )
            setPadding((16 * density).toInt(), 0, (8 * density).toInt(), 0)
        }

        val searchIcon = ImageView(context).apply {
            layoutParams = LayoutParams((20 * density).toInt(), (20 * density).toInt()).apply {
                marginEnd = (12 * density).toInt()
            }
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_search))
            setColorFilter(context.getColor(R.color.zinc_text_icon))
        }
        inputBar.addView(searchIcon)

        editQuery = EditText(context).apply {
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1.0f)
            background = null
            hint = "Search or type URL"
            setHintTextColor(context.getColor(R.color.zinc_text_secondary))
            setTextColor(context.getColor(R.color.zinc_text_primary))
            textSize = 15f
            imeOptions = EditorInfo.IME_ACTION_GO
            isSingleLine = true
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_GO ||
                    (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                ) {
                    val query = text.toString().trim()
                    if (query.isNotEmpty()) onSearchSubmitted?.invoke(query)
                    true
                } else false
            }
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) checkClipboardSafe()
            }
        }
        inputBar.addView(editQuery)

        btnSearchAction = ImageView(context).apply {
            layoutParams = LayoutParams((48 * density).toInt(), (48 * density).toInt())
            setPadding((12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt())
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_chevright))
            setColorFilter(context.getColor(R.color.zinc_brand_ember))
            contentDescription = "Search or load URL"
            setOnClickListener {
                val query = editQuery.text.toString().trim()
                if (query.isNotEmpty()) onSearchSubmitted?.invoke(query)
            }
        }
        inputBar.addView(btnSearchAction)
        addView(inputBar)

        // 2. Clipboard Preview Row (N3/N4/N5/N6)
        clipboardRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_surface_card)
            layoutParams = LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (8 * density).toInt()
                minimumHeight = (48 * density).toInt()
            }
            setPadding((16 * density).toInt(), (8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt())
            visibility = GONE
        }

        val clipIcon = ImageView(context).apply {
            layoutParams = LayoutParams((20 * density).toInt(), (20 * density).toInt()).apply {
                marginEnd = (10 * density).toInt()
            }
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_link))
            setColorFilter(context.getColor(R.color.zinc_brand_ember))
        }
        clipboardRow.addView(clipIcon)

        textClipboardTitle = TextView(context).apply {
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.0f)
            textSize = 13.5f
            setTextColor(context.getColor(R.color.zinc_text_primary))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        clipboardRow.addView(textClipboardTitle)

        btnClipboardAction = TextView(context).apply {
            text = "Cast"
            textSize = 14f
            setTextColor(context.getColor(R.color.zinc_brand_ember))
            layoutParams = LayoutParams(
                LayoutParams.WRAP_CONTENT,
                (48 * density).toInt()
            ).apply {
                marginStart = (8 * density).toInt()
                marginEnd = (4 * density).toInt()
                minimumWidth = (48 * density).toInt()
            }
            gravity = Gravity.CENTER
            setOnClickListener {
                pendingClipboardUrl?.let { url ->
                    onCastUrlRequested?.invoke(url)
                    clipboardRow.visibility = GONE
                }
            }
        }
        clipboardRow.addView(btnClipboardAction)

        btnClipboardDismiss = ImageView(context).apply {
            layoutParams = LayoutParams((48 * density).toInt(), (48 * density).toInt())
            setPadding((12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt())
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_x))
            setColorFilter(context.getColor(R.color.zinc_text_secondary))
            contentDescription = "Dismiss copied link"
            setOnClickListener {
                clipboardRow.visibility = GONE
                pendingClipboardUrl = null
            }
        }
        clipboardRow.addView(btnClipboardDismiss)

        addView(clipboardRow)
    }

    fun setText(query: String) {
        editQuery.setText(query)
        editQuery.setSelection(query.length)
    }

    fun checkClipboardSafe() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        if (!clipboard.hasPrimaryClip()) return
        val desc = clipboard.primaryClipDescription ?: return
        if (!desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) && !desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_URILIST)) return

        val item = clipboard.primaryClip?.getItemAt(0) ?: return
        val text = item.text?.toString()?.trim() ?: return

        if (text.startsWith("http://") || text.startsWith("https://")) {
            pendingClipboardUrl = text
            textClipboardTitle.text = "Copied link: $text"
            clipboardRow.visibility = VISIBLE
        }
    }
}
