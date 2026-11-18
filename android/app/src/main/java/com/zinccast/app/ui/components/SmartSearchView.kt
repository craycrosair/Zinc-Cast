package com.zinccast.app.ui.components

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import com.zinccast.app.R
import com.zinccast.app.core.Input
import com.zinccast.app.core.InputIntent
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.zinc

/**
 * "Search or type URL" (decision 8): no QR, no mic. The copied-link row is read only when the
 * user focuses the field (no polling), shows domain + path only, has a visible dismiss, and a
 * dismissed clip never reappears. Nothing navigates or casts without an explicit tap.
 */
class SmartSearchView(context: Context, private val clipAbove: Boolean = false) : LinearLayout(context) {

    var onSubmit: ((InputIntent) -> Unit)? = null
    var onFocusChanged: ((Boolean) -> Unit)? = null

    val field: LinearLayout = Zui.hbox(context)
    val edit: EditText
    private val leadIcon: ImageView
    private val clear: ImageView
    val trailing: LinearLayout = Zui.hbox(context)
    private val clipRow: LinearLayout
    private val clipPreview = Zui.text(context, ZType.META, R.color.zinc_text_secondary, "", 1)
    private var clipText: String? = null
    /** 2 dp page-load line along the bottom of the field (B4). */
    val loadLine: ProgressBar
    /** Text shown while not focused (e.g. the page's domain in Browser). */
    var idleDisplay: String? = null
        set(v) { field = v; if (!edit.hasFocus()) edit.setText(v ?: "") }

    init {
        orientation = VERTICAL
        field.apply {
            background = Zui.surface(context, R.color.zinc_surface_field, 24f, R.color.zinc_line_field)
            minimumHeight = Zui.dp(context, 48)
            setPadding(Zui.dp(context, 14), 0, Zui.dp(context, 4), 0)
        }
        leadIcon = Zui.icon(context, R.drawable.ic_zinc_search, 18).apply {
            (layoutParams as MarginLayoutParams).marginEnd = Zui.dp(context, 10)
        }
        field.addView(leadIcon)
        edit = EditText(context).apply {
            Zui.style(this, ZType.BODY)
            background = null
            setPadding(0, 0, 0, 0)
            hint = "Search or type URL"
            setHintTextColor(context.getColor(R.color.zinc_text_secondary))
            setTextColor(context.getColor(R.color.zinc_text_primary))
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_VARIATION_URI
            layoutParams = Zui.lp(0, Zui.dp(context, 48), 1f)
            contentDescription = "Search or type URL"
            setOnEditorActionListener { _, id, ev ->
                if (id == EditorInfo.IME_ACTION_GO || (ev?.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)) {
                    submit(text.toString()); true
                } else false
            }
            setOnFocusChangeListener { _, has ->
                if (has) { setText(if (text.toString() == idleDisplay) currentFull ?: text else text); selectAll(); readClipboard() }
                else { clipRow.visibility = GONE; if (idleDisplay != null) setText(idleDisplay) }
                updateClear(); onFocusChanged?.invoke(has)
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = updateClear()
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        field.addView(edit)
        clear = Zui.iconButton(context, R.drawable.ic_zinc_x, "Clear text", R.color.zinc_text_secondary) { edit.setText("") }.apply {
            visibility = GONE
        }
        field.addView(clear)
        field.addView(trailing)

        loadLine = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_accent))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, Zui.dp(context, 2)).apply {
                marginStart = Zui.dp(context, 22); marginEnd = Zui.dp(context, 22); topMargin = -Zui.dp(context, 2)
            }
            visibility = GONE
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        clipRow = Zui.hbox(context).apply {
            background = Zui.surface(context, R.color.zinc_surface_card, Zui.R_LG, R.color.zinc_line_field)
            minimumHeight = Zui.dp(context, 56)
            setPadding(Zui.dp(context, 14), Zui.dp(context, 6), Zui.dp(context, 4), Zui.dp(context, 6))
            visibility = GONE
            addView(Zui.icon(context, R.drawable.ic_zinc_link, 18, R.color.zinc_accent).apply {
                (layoutParams as MarginLayoutParams).marginEnd = Zui.dp(context, 12)
            })
            val col = Zui.vbox(context).apply { layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
            col.addView(Zui.text(context, ZType.BODY_STRONG, value = "Link that you copied"))
            col.addView(clipPreview)
            addView(col)
            addView(Zui.iconButton(context, R.drawable.ic_zinc_x, "Dismiss copied link", R.color.zinc_text_secondary) {
                context.zinc.prefs.dismissedClip = clipText
                clipText = null
                this.visibility = GONE
            })
            Zui.pressable(this, Zui.R_LG)
            setOnClickListener {
                val t = clipText ?: return@setOnClickListener
                visibility = GONE
                edit.setText(t); edit.setSelection(t.length)
                submit(t)
            }
        }

        if (clipAbove) { addView(clipRow, gap(bottom = true)); addView(field); addView(loadLine) }
        else { addView(field); addView(loadLine); addView(clipRow, gap(bottom = false)) }
    }

    /** Full URL of the current page; shown when the user focuses the field. */
    var currentFull: String? = null

    private fun gap(bottom: Boolean) = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
        if (bottom) bottomMargin = Zui.dp(context, 8) else topMargin = Zui.dp(context, 8)
    }

    private fun updateClear() {
        clear.visibility = if (edit.hasFocus() && edit.text.isNotEmpty()) VISIBLE else GONE
    }

    fun setLeadIcon(res: Int, tint: Int = R.color.zinc_text_icon) {
        leadIcon.setImageResource(res); leadIcon.setColorFilter(context.getColor(tint))
    }

    private fun submit(raw: String) {
        val intent = Input.classify(raw) ?: return
        dismissKeyboard()
        onSubmit?.invoke(intent)
    }

    fun dismissKeyboard() {
        edit.clearFocus()
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(edit.windowToken, 0)
    }

    private fun readClipboard() {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val desc = cm.primaryClipDescription ?: return
        if (!desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) && !desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_URILIST)) return
        val text = cm.primaryClip?.getItemAt(0)?.text?.toString()?.trim() ?: return
        if (text == context.zinc.prefs.dismissedClip) return
        val preview = Input.redactForPreview(text) ?: return
        clipText = text
        clipPreview.text = preview
        clipRow.visibility = VISIBLE
    }
}

/** Speed Dial tiles (Home row / New Tab grid): letter tile + label, plus an Add tile. */
class ShortcutsView(context: Context, private val columns: Int) : LinearLayout(context) {
    var onOpen: ((String) -> Unit)? = null
    var onAdd: (() -> Unit)? = null

    init { orientation = VERTICAL }

    fun bind(items: List<com.zinccast.app.model.Shortcut>) {
        removeAllViews()
        val tiles = items.map { s -> tile(s.title, Zui.initials(s.title), false) { onOpen?.invoke(s.url) } } +
            tile("Add", null, true) { onAdd?.invoke() }
        tiles.chunked(columns).forEach { rowTiles ->
            val row = Zui.hbox(context).apply { gravity = Gravity.TOP }
            rowTiles.forEach { row.addView(it) }
            repeat(columns - rowTiles.size) { row.addView(View(context).apply { layoutParams = Zui.lp(0, 1, 1f) }) }
            addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = Zui.dp(context, 12) })
        }
    }

    private fun tile(label: String, letters: String?, isAdd: Boolean, click: () -> Unit): View = Zui.vbox(context).apply {
        gravity = Gravity.CENTER_HORIZONTAL
        layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        val disc = android.widget.FrameLayout(context).apply {
            background = if (isAdd) Zui.rounded(context, 0, 26f, context.getColor(R.color.zinc_line_control), 1.2f)
            else Zui.surface(context, R.color.zinc_surface_tile, 26f, R.color.zinc_line_field)
            layoutParams = Zui.lp(Zui.dp(context, 52), Zui.dp(context, 52))
            if (isAdd) addView(Zui.icon(context, R.drawable.ic_zinc_plus, 20, R.color.zinc_text_primary).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(Zui.dp(context, 20), Zui.dp(context, 20), Gravity.CENTER)
            }) else addView(Zui.text(context, ZType.BODY_STRONG, value = letters ?: "").apply {
                typeface = Zui.typeface(context, 700)
                layoutParams = android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)
            })
        }
        addView(disc)
        addView(Zui.text(context, ZType.MICRO, R.color.zinc_text_secondary, label, 1).apply {
            gravity = Gravity.CENTER; setPadding(Zui.dp(context, 2), Zui.dp(context, 6), Zui.dp(context, 2), 0)
        })
        contentDescription = if (isAdd) "Add shortcut" else "Open $label"
        minimumHeight = Zui.dp(context, 76)
        Zui.pressable(this, Zui.R_XL)
        setOnClickListener { click() }
    }
}
