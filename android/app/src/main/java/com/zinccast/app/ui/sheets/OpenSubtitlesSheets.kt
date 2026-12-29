package com.zinccast.app.ui.sheets

import android.content.Context
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zinccast.app.R
import com.zinccast.app.core.ZincPrefs
import com.zinccast.app.player.OpenSubtitles
import com.zinccast.app.player.TrackOptions
import com.zinccast.app.player.WrapLayout
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Asks for the person's own OpenSubtitles key; an empty field removes it. [onSaved] runs after either. */
fun openSubtitlesKeyDialog(context: Context, prefs: ZincPrefs, onSaved: () -> Unit) {
    val input = EditText(context).apply {
        Zui.style(this, ZType.BODY)
        setText(prefs.openSubtitlesKey.orEmpty())
        hint = "Your API key"
        contentDescription = "OpenSubtitles API key"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        // The keyboard shouldn't learn it.
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        filters = arrayOf(InputFilter.LengthFilter(200))
        isSingleLine = true
        setTextColor(context.getColor(R.color.zinc_text_primary))
        setHintTextColor(context.getColor(R.color.zinc_text_secondary))
    }
    val dialog = MaterialAlertDialogBuilder(context)
        .setTitle("OpenSubtitles key")
        .setMessage(
            "Zinc Cast looks for subtitles with a key of your own. Make a free account on opensubtitles.com, " +
                "open API consumers in your profile there, create one and paste its key here.\n\n" +
                "The key stays on this phone and is left out of backups. Leave this empty to remove it.",
        )
        .setView(FrameLayout(context).apply {
            val p = Zui.dp(context, Zui.S5)
            setPadding(p, Zui.dp(context, 8), p, 0)
            addView(input)
        })
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Save", null)
        .show()
    dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
        val key = input.text.toString().trim()
        if (key.isNotEmpty() && !ZincPrefs.isKey(key)) { input.error = "A key has only letters and digits."; return@setOnClickListener }
        prefs.openSubtitlesKey = key.ifEmpty { null }
        dialog.dismiss()
        onSaved()
    }
}

/** Searches OpenSubtitles for the video that plays. Nothing is sent before Search is pressed. */
class SubtitleSearchSheet(
    context: Context,
    title: String,
    private val service: OpenSubtitles,
    private val prefs: ZincPrefs,
    /** Languages to look for first; the person can also look for all. */
    private val languages: List<String>,
    private val onFile: (OpenSubtitles.File, OpenSubtitles.Found) -> Unit,
) : ZincSheet(context, "Search subtitles online", "OpenSubtitles.com") {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var work: Job? = null
    private var everywhere = languages.isEmpty()
    private val results = Zui.vbox(context)
    private val note = Zui.text(context, ZType.META, R.color.zinc_text_secondary, "").apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val field = EditText(context).apply {
        Zui.style(this, ZType.BODY)
        setText(OpenSubtitles.wordsFor(title))
        hint = "Film or episode"
        contentDescription = "Film or episode"
        setHintTextColor(context.getColor(R.color.zinc_text_tertiary)); setTextColor(context.getColor(R.color.zinc_text_primary))
        background = Zui.surface(context, R.color.zinc_surface_field, 12f, R.color.zinc_line_control)
        setPadding(Zui.dp(context, 14), 0, Zui.dp(context, 14), 0)
        filters = arrayOf(InputFilter.LengthFilter(120))
        isSingleLine = true
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        setOnEditorActionListener { _, action, _ -> (action == EditorInfo.IME_ACTION_SEARCH).also { if (it) search() } }
    }
    private val setUp = Zui.vbox(context).apply {
        addView(Zui.text(context, ZType.BODY, R.color.zinc_text_secondary,
            "This needs a free OpenSubtitles account and a key of your own.").margins(bottom = 12))
        addView(Zui.primaryButton(context, "Add your key") { openSubtitlesKeyDialog(context, prefs) { showParts() } }, Zui.lp(h = Zui.dp(context, 52)))
    }
    private val searching = Zui.vbox(context)

    init {
        searching.addView(field, Zui.lp(h = Zui.dp(context, 48)))
        if (languages.isNotEmpty()) searching.addView(WrapLayout(context, Zui.dp(context, Zui.S2)).apply {
            val some = Zui.chip(context, languages.joinToString(", ") { TrackOptions.languageLabel(it) }, true) {}
            val all = Zui.chip(context, "All languages", false) {}
            fun pick(every: Boolean) { everywhere = every; Zui.setChipSelected(some, !every); Zui.setChipSelected(all, every) }
            some.setOnClickListener { pick(false) }
            all.setOnClickListener { pick(true) }
            addView(some); addView(all)
        }, Zui.lp().apply { topMargin = Zui.dp(context, 10) })
        searching.addView(Zui.primaryButton(context, "Search", R.drawable.ic_zinc_search) { search() },
            Zui.lp(h = Zui.dp(context, 52)).apply { topMargin = Zui.dp(context, 10) })
        searching.addView(Zui.text(context, ZType.META, R.color.zinc_text_tertiary,
            "Search sends the words above to OpenSubtitles.com.").margins(top = 8))
        body.addView(setUp)
        body.addView(searching)
        body.addView(note.margins(top = 10, bottom = 10))
        body.addView(results)
        showParts()
    }

    private fun showParts() {
        val ready = prefs.openSubtitlesKey != null
        setUp.visibility = if (ready) View.GONE else View.VISIBLE
        for (v in listOf(searching, note, results)) v.visibility = if (ready) View.VISIBLE else View.GONE
    }

    private fun search() {
        val key = prefs.openSubtitlesKey ?: return
        val words = field.text.toString()
        ctx.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(field.windowToken, 0)
        run("Searching…") {
            val found = withContext(Dispatchers.IO) { service.search(key, words, if (everywhere) emptyList() else languages) }
            results.removeAllViews()
            note.text = when {
                found.isEmpty() && !everywhere -> "Nothing found. Try all languages, or fewer words."
                found.isEmpty() -> "Nothing found. Try fewer words, or the film's original name."
                else -> "The best match has the same name as your file."
            }
            for (f in found) results.addView(Zui.listRow(ctx, null, f.name, meta(f)) { fetch(f) }, Zui.lp().apply { bottomMargin = Zui.dp(ctx, 6) })
        }
    }

    private fun fetch(f: OpenSubtitles.Found) {
        val key = prefs.openSubtitlesKey ?: return
        run("Getting the subtitles…") {
            val file = withContext(Dispatchers.IO) { service.download(key, f.fileId) }
            dismiss()
            onFile(file, f)
        }
    }

    /** One thing at a time: a second tap while a file is on its way would count as a second download. */
    private fun run(doing: String, what: suspend () -> Unit) {
        if (work?.isActive == true) return
        note.text = doing
        work = scope.launch {
            try { what() } catch (e: OpenSubtitles.Refused) { note.text = e.message }
        }
    }

    // Not onDismissed: the player listens for the end of its sheets itself.
    override fun dismiss() {
        scope.cancel()
        super.dismiss()
    }

    private companion object {
        fun meta(f: OpenSubtitles.Found): String = listOfNotNull(
            f.language?.let { TrackOptions.languageLabel(it) },
            String.format(java.util.Locale.getDefault(), "%,d downloads", f.downloads),
            "trusted".takeIf { f.trusted },
            "for the hard of hearing".takeIf { f.hearingImpaired },
            "translated by a machine".takeIf { f.translatedByMachine },
        ).joinToString(" · ")
    }
}
