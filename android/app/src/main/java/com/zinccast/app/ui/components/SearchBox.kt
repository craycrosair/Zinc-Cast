package com.zinccast.app.ui.components

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import com.zinccast.app.R
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.ZType

/** A search field for one screen's own list. */
class SearchBox(context: Context, hint: String, onText: (String) -> Unit) : LinearLayout(context) {
    val edit = EditText(context)
    private val clear = Zui.iconButton(context, R.drawable.ic_zinc_x, "Clear search", R.color.zinc_text_secondary) { edit.setText("") }

    init {
        gravity = android.view.Gravity.CENTER_VERTICAL
        background = Zui.surface(context, R.color.zinc_surface_field, 24f, R.color.zinc_line_field)
        minimumHeight = Zui.dp(context, 48)
        setPadding(Zui.dp(context, 14), 0, Zui.dp(context, 4), 0)
        addView(Zui.icon(context, R.drawable.ic_zinc_search, 18).apply { (layoutParams as MarginLayoutParams).marginEnd = Zui.dp(context, 10) })
        edit.apply {
            Zui.style(this, ZType.BODY)
            background = null
            setPadding(0, 0, 0, 0)
            this.hint = hint
            setHintTextColor(context.getColor(R.color.zinc_text_secondary))
            setTextColor(context.getColor(R.color.zinc_text_primary))
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setOnEditorActionListener { _, id, ev ->
                (id == EditorInfo.IME_ACTION_SEARCH || (ev?.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)).also { if (it) hideKeyboard() }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                    clear.visibility = if (s.isNullOrEmpty()) GONE else VISIBLE
                    onText(s?.toString().orEmpty())
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        addView(edit, Zui.lp(0, Zui.dp(context, 48), 1f))
        addView(clear.apply { visibility = GONE })
    }

    fun hideKeyboard() {
        edit.clearFocus()
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(edit.windowToken, 0)
    }
}
