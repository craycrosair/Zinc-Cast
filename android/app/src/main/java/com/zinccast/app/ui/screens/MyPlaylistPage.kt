package com.zinccast.app.ui.screens

import android.content.Context
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import com.zinccast.app.R
import com.zinccast.app.core.Edition
import com.zinccast.app.core.Input
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins

/**
 * Add a user playlist (M3U/M3U8 link or downloaded file).
 */
internal class AddPlaylistPage(context: Context, onBack: () -> Unit) : LinearLayout(context) {

    var onAddUrl: ((String, String?) -> Unit)? = null
    var onPickFile: (() -> Unit)? = null
    var onCancel: (() -> Unit)? = null

    private var lastUrl = ""
    private var lastName = ""
    private var currentCanAdd = true
    private var addingColumn: LinearLayout? = null
    private var addingStageView: TextView? = null
    private var lastStageKind: String? = null

    private val scroll = NestedScrollView(context)
    private val content = FrameLayout(context)
    private val formColumn = Zui.vbox(context)

    private val urlField: EditText
    private val nameField: EditText
    private val hintText: TextView
    private val addButton: View
    private val importButton: View
    private val limitText: TextView

    init {
        orientation = VERTICAL
        setBackgroundColor(context.getColor(R.color.zinc_surface_0))

        addView(GroupedList.topBar(context, "Add playlist", "Back to Live", onBack))

        formColumn.setPadding(Zui.dp(context, Zui.S5), Zui.dp(context, 8), Zui.dp(context, Zui.S5), 0)

        // 1. PLAYLIST LINK (M3U)
        formColumn.addView(Zui.text(context, ZType.EYEBROW, R.color.zinc_text_secondary, "PLAYLIST LINK (M3U)"))
        urlField = EditText(context).apply {
            Zui.style(this, ZType.BODY)
            hint = "https://"
            setHintTextColor(context.getColor(R.color.zinc_text_tertiary))
            setTextColor(context.getColor(R.color.zinc_text_primary))
            background = Zui.surface(context, R.color.zinc_surface_field, 12f, R.color.zinc_line_control)
            setPadding(Zui.dp(context, 14), 0, Zui.dp(context, 14), 0)
            isSingleLine = true
            inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_DONE
            contentDescription = "Playlist link (M3U)"
            layoutParams = Zui.lp(h = Zui.dp(context, 52)).apply { topMargin = Zui.dp(context, 6) }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    submit()
                    true
                } else false
            }
        }
        formColumn.addView(urlField)

        hintText = Zui.text(context, ZType.META, R.color.zinc_text_secondary, "Use the https link your provider gave you.").apply {
            setPadding(0, Zui.dp(context, 6), 0, 0)
        }
        formColumn.addView(hintText)

        // 2. NAME (OPTIONAL)
        formColumn.addView(Zui.text(context, ZType.EYEBROW, R.color.zinc_text_secondary, "NAME (OPTIONAL)").margins(top = 16))
        nameField = EditText(context).apply {
            Zui.style(this, ZType.BODY)
            hint = "e.g. Sports pack"
            setHintTextColor(context.getColor(R.color.zinc_text_tertiary))
            setTextColor(context.getColor(R.color.zinc_text_primary))
            background = Zui.surface(context, R.color.zinc_surface_field, 12f, R.color.zinc_line_control)
            setPadding(Zui.dp(context, 14), 0, Zui.dp(context, 14), 0)
            isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(60))
            contentDescription = "Playlist name (optional)"
            layoutParams = Zui.lp(h = Zui.dp(context, 52)).apply { topMargin = Zui.dp(context, 6) }
        }
        formColumn.addView(nameField)

        limitText = Zui.text(context, ZType.BODY, R.color.zinc_status_warning, "You can keep up to 20 playlists. Remove one to add another.").apply {
            visibility = GONE
            setPadding(0, Zui.dp(context, 10), 0, 0)
        }
        formColumn.addView(limitText)

        // 3. Primary button: Add playlist
        addButton = Zui.primaryButton(context, "Add playlist") { submit() }.apply {
            layoutParams = Zui.lp(h = Zui.dp(context, 48)).apply { topMargin = Zui.dp(context, Zui.S5) }
        }
        formColumn.addView(addButton)

        // 4. Divider "or"
        val dividerRow = Zui.hbox(context).apply {
            minimumHeight = Zui.dp(context, 32)
            addView(View(context).apply {
                setBackgroundColor(context.getColor(R.color.zinc_line_field))
                layoutParams = Zui.lp(0, (Zui.dp(context, 1) / 2).coerceAtLeast(1), 1f)
            })
            addView(Zui.text(context, ZType.META, R.color.zinc_text_tertiary, "or").apply {
                setPadding(Zui.dp(context, 12), 0, Zui.dp(context, 12), 0)
            })
            addView(View(context).apply {
                setBackgroundColor(context.getColor(R.color.zinc_line_field))
                layoutParams = Zui.lp(0, (Zui.dp(context, 1) / 2).coerceAtLeast(1), 1f)
            })
        }
        formColumn.addView(dividerRow.margins(top = 10, bottom = 10))

        // 5. Ghost button: Import a downloaded file
        importButton = Zui.ghostButton(context, "Import a downloaded file (M3U/M3U8)") {
            onPickFile?.invoke()
        }.apply {
            layoutParams = Zui.lp(h = Zui.dp(context, 48))
        }
        formColumn.addView(importButton)

        // 6. META description
        formColumn.addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary,
            "First save the playlist file to this phone or a storage app, then choose it here. ${Edition.NAME} copies the channel list; it doesn't download the file for you. Use this when your link is http or on your home network. The channels themselves still play from their own addresses.").margins(top = 16))

        // 7. META disclaimer
        formColumn.addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary,
            "${Edition.NAME} doesn't provide TV channels. Add a playlist you have the right to use.").margins(top = 16, bottom = 24))

        scroll.addView(formColumn)
        content.addView(scroll, LayoutParams(-1, -1))
        addView(content, Zui.lp(h = 0, weight = 1f))
    }

    private fun submit() {
        if (!currentCanAdd) return
        val link = urlField.text.toString().trim()
        val name = nameField.text.toString().trim()
        lastUrl = link
        lastName = name

        when {
            link.isEmpty() -> showInlineError("Paste your playlist link first.")
            link.startsWith("http://", ignoreCase = true) -> showInlineError(
                "This link isn't secure (http). Ask your provider for an https link, or save the playlist file to this phone and import it."
            )
            !link.startsWith("https://", ignoreCase = true) || !Input.isValidHttpUrl(link) -> showInlineError(
                "That doesn't look like a web link. It should start with https://"
            )
            else -> onAddUrl?.invoke(link, name.ifBlank { null })
        }
    }

    private fun showInlineError(msg: String) {
        hintText.text = msg
        hintText.setTextColor(context.getColor(R.color.zinc_status_danger))
        hintText.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        hintText.announceForAccessibility(msg)
    }

    fun showForm(prefillUrl: String = lastUrl, canAdd: Boolean = true) {
        currentCanAdd = canAdd
        addingColumn = null
        addingStageView = null
        lastStageKind = null
        if (content.indexOfChild(scroll) < 0) {
            content.removeAllViews()
            content.addView(scroll, LayoutParams(-1, -1))
        }

        if (prefillUrl.isNotEmpty()) {
            urlField.setText(prefillUrl)
        }
        if (lastName.isNotEmpty()) {
            nameField.setText(lastName)
        }

        hintText.text = "Use the https link your provider gave you."
        hintText.setTextColor(context.getColor(R.color.zinc_text_secondary))

        if (!canAdd) {
            addButton.isEnabled = false
            addButton.alpha = 0.45f
            importButton.isEnabled = false
            importButton.alpha = 0.45f
            limitText.visibility = View.VISIBLE
        } else {
            addButton.isEnabled = true
            addButton.alpha = 1f
            importButton.isEnabled = true
            importButton.alpha = 1f
            limitText.visibility = View.GONE
        }
    }

    fun showAdding(label: String) {
        content.removeAllViews()
        val stageView = Zui.text(context, ZType.META, R.color.zinc_text_secondary, "Connecting…").apply {
            contentDescription = "Connecting…"
        }
        stageView.margins(top = 4)
        val col = Zui.vbox(context).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(Zui.dp(context, Zui.S6), Zui.dp(context, 48), Zui.dp(context, Zui.S6), 0)
            addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = true
                indeterminateTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_accent))
                layoutParams = Zui.lp(Zui.dp(context, 160), Zui.dp(context, 4))
            })
            addView(Zui.text(context, ZType.BODY_STRONG, value = "Importing playlist…").margins(top = 16))
            addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, label).margins(top = 4))
            addView(stageView)
            addView(Zui.ghostButton(context, "Cancel") { onCancel?.invoke() }.margins(top = 24))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        addingColumn = col
        addingStageView = stageView
        lastStageKind = stageKind("Connecting…")
        content.addView(col, LayoutParams(-1, -2))
    }

    fun updateAddingStage(stage: String) {
        val stageView = addingStageView ?: return
        val col = addingColumn ?: return
        if (col.parent !== content) return
        if (stageView.text.toString() == stage) return
        val kind = stageKind(stage)
        val kindChanged = kind != lastStageKind
        lastStageKind = kind
        col.accessibilityLiveRegion = if (kindChanged) {
            View.ACCESSIBILITY_LIVE_REGION_POLITE
        } else {
            View.ACCESSIBILITY_LIVE_REGION_NONE
        }
        stageView.text = stage
        stageView.contentDescription = stage
    }

    private fun stageKind(stage: String): String =
        stage.trimStart().takeWhile { it.isLetter() }.ifEmpty { stage }

    fun showError(title: String, body: String) {
        showForm(urlField.text.toString().trim(), canAdd = currentCanAdd)
        val fullMsg = "$title. $body"
        showInlineError(fullMsg)
    }

    fun setBottomInset(px: Int) {
        scroll.setPadding(0, 0, 0, px + Zui.dp(context, Zui.S6))
    }
}
