package com.zinccast.app.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.zinccast.app.R
import com.zinccast.app.core.LocalMedia
import com.zinccast.app.model.LocalVideo
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.ZType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Library › Local media (L1–L3): the videos on this phone from MediaStore. Downloads and
 * Playlists (L4–L6) are not shown because no download manager or playlist store exists yet;
 * showing them would mean showing invented items (docs/ZINC_CAST_DEFECT_REMEDIATION_REPORT.md).
 */
class LibraryScreen(context: Context) : FrameLayout(context) {

    var onRequestPermission: (() -> Unit)? = null
    var onVideo: ((LocalVideo) -> Unit)? = null

    private val title = Zui.text(context, ZType.DISPLAY, value = "Library")
    private val count = Zui.text(context, ZType.META, R.color.zinc_text_secondary, "")
    private val list = RecyclerView(context)
    private val state = FrameLayout(context)
    private val adapter = VideoAdapter()
    private var scanJob: Job? = null
    private var loaded = false
    private var bottomInset = 0

    init {
        setBackgroundColor(context.getColor(R.color.zinc_surface_0))
        val col = Zui.vbox(context)
        col.setPadding(Zui.dp(context, Zui.S5), Zui.dp(context, 16), Zui.dp(context, Zui.S5), 0)
        androidx.core.view.ViewCompat.setAccessibilityHeading(title, true)
        col.addView(title)
        col.addView(count.apply { setPadding(0, Zui.dp(context, 4), 0, Zui.dp(context, 12)) })
        addView(col, LayoutParams(-1, -2))
        val span = if (resources.configuration.screenWidthDp >= 840) 4 else if (resources.configuration.screenWidthDp >= 600) 3 else 2
        list.layoutManager = GridLayoutManager(context, span)
        list.adapter = adapter
        list.clipToPadding = false
        list.setPadding(Zui.dp(context, 14), 0, Zui.dp(context, 14), Zui.dp(context, 120))
        addView(list, LayoutParams(-1, -1).apply { topMargin = Zui.dp(context, 84) })
        addView(state, LayoutParams(-1, -1).apply { topMargin = Zui.dp(context, 84) })
    }

    fun setBottomInset(px: Int) {
        bottomInset = px
        list.setPadding(list.paddingLeft, 0, list.paddingRight, px + Zui.dp(context, Zui.S6))
        state.setPadding(0, 0, 0, px)
    }

    /** Called when the screen becomes visible and after a permission result. */
    fun refresh(force: Boolean = false) {
        if (!LocalMedia.hasPermission(context)) { showPermission(); return }
        if (loaded && !force) return
        scanJob?.cancel()
        showScanning()
        val owner = findViewTreeLifecycleOwner() ?: return
        scanJob = owner.lifecycleScope.launch {
            val items = runCatching { LocalMedia.scan(context) }.getOrElse { emptyList() }
            loaded = true
            adapter.submit(items)
            count.text = if (items.isEmpty()) "" else "${items.size} video${if (items.size == 1) "" else "s"} on this phone"
            if (items.isEmpty()) showEmpty() else { state.visibility = GONE; list.visibility = VISIBLE }
        }
    }

    private fun showState(v: View) {
        list.visibility = GONE
        state.removeAllViews()
        state.addView(v, LayoutParams(-1, -2, Gravity.CENTER_VERTICAL))
        state.visibility = VISIBLE
    }

    private fun showPermission() {
        count.text = ""
        showState(Zui.emptyState(context, R.drawable.ic_zinc_folder, "Allow access to your videos",
            "Zinc Cast lists the videos stored on this phone so you can play them. Nothing leaves your phone.",
            "Allow access", R.drawable.ic_zinc_check) { onRequestPermission?.invoke() })
    }

    private fun showScanning() {
        count.text = "Finding videos…"
        showState(ProgressBar(context).apply {
            indeterminateTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_accent))
            contentDescription = "Finding videos"
        })
    }

    private fun showEmpty() = showState(Zui.emptyState(context, R.drawable.ic_zinc_folder, "No videos on this phone yet",
        "Videos you record or save appear here.", "Search again", R.drawable.ic_zinc_refresh) { refresh(force = true) })

    // ---------------------------------------------------------------- grid
    private val thumbs = LruCache<Long, Bitmap>(60)
    private var castingUri: String? = null
    private var castingTv: String? = null

    /** Marks the item being cast (L1: "/ On <TV>"). */
    fun setCasting(uri: String?, tv: String?) {
        if (uri == castingUri && tv == castingTv) return
        castingUri = uri; castingTv = tv
        adapter.notifyDataSetChanged()
    }

    private inner class VideoAdapter : RecyclerView.Adapter<VideoAdapter.VH>() {
        private var items: List<LocalVideo> = emptyList()
        fun submit(list: List<LocalVideo>) { items = list; notifyDataSetChanged() }
        override fun getItemCount() = items.size

        inner class VH(val root: LinearLayout, val art: ImageView, val dur: TextView, val name: TextView, val meta: TextView) :
            RecyclerView.ViewHolder(root) { var job: Job? = null }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val ctx = parent.context
            val art = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            val dur = Zui.text(ctx, ZType.NUMERIC, R.color.zinc_text_primary).apply {
                background = Zui.rounded(ctx, 0xB308080C.toInt(), Zui.R_XS)
                setPadding(Zui.dp(ctx, 6), Zui.dp(ctx, 2), Zui.dp(ctx, 6), Zui.dp(ctx, 2))
            }
            val frame = FrameLayout(ctx).apply {
                background = Zui.surface(ctx, R.color.zinc_surface_tile, Zui.R_MD, R.color.zinc_line_field)
                clipToOutline = true
                addView(Zui.icon(ctx, R.drawable.ic_zinc_play, 22).apply { layoutParams = LayoutParams(Zui.dp(ctx, 22), Zui.dp(ctx, 22), Gravity.CENTER) })
                addView(art, LayoutParams(-1, -1))
                addView(dur, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, Zui.dp(ctx, 6), Zui.dp(ctx, 6)) })
            }
            val name = Zui.text(ctx, ZType.BODY_STRONG, value = "", lines = 2)
            val meta = Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, "", 1)
            val root = Zui.vbox(ctx).apply {
                setPadding(Zui.dp(ctx, 6), Zui.dp(ctx, 6), Zui.dp(ctx, 6), Zui.dp(ctx, 10))
                addView(frame, Zui.lp(h = Zui.dp(ctx, 96)))
                addView(name.apply { setPadding(0, Zui.dp(ctx, 8), 0, 0) })
                addView(meta.apply { setPadding(0, Zui.dp(ctx, 2), 0, 0) })
                layoutParams = RecyclerView.LayoutParams(-1, -2)
                Zui.pressable(this, Zui.R_MD)
            }
            return VH(root, art, dur, name, meta)
        }

        override fun onBindViewHolder(h: VH, position: Int) {
            val v = items[position]
            h.root.tag = v.id
            h.name.text = v.title
            val onTv = v.uri == castingUri
            h.meta.text = if (onTv) "/ On ${castingTv ?: "TV"}"
            else listOfNotNull(v.mime?.substringAfter('/')?.uppercase(), formatSize(v.sizeBytes)).joinToString(" · ")
            h.meta.setTextColor(context.getColor(if (onTv) R.color.zinc_accent else R.color.zinc_text_secondary))
            h.dur.text = Zui.formatTime(v.durationMs)
            h.dur.visibility = if (v.durationMs > 0) View.VISIBLE else View.GONE
            h.root.contentDescription = "${v.title}, ${Zui.formatTime(v.durationMs)}" + if (onTv) ", playing on ${castingTv ?: "TV"}" else ""
            h.root.setOnClickListener { onVideo?.invoke(v) }
            h.art.setImageBitmap(thumbs.get(v.id))
            h.job?.cancel()
            if (thumbs.get(v.id) == null && Build.VERSION.SDK_INT >= 29) {
                val owner = findViewTreeLifecycleOwner() ?: return
                h.job = owner.lifecycleScope.launch {
                    val bmp = withContext(Dispatchers.IO) {
                        runCatching { context.contentResolver.loadThumbnail(Uri.parse(v.uri), Size(360, 200), null) }.getOrNull()
                    }
                    if (bmp != null) { thumbs.put(v.id, bmp); if (h.root.tag == v.id) h.art.setImageBitmap(bmp) }
                }
            }
        }
    }

    private fun formatSize(b: Long): String? = when {
        b <= 0 -> null
        b >= 1_000_000_000 -> "%.1f GB".format(b / 1e9)
        else -> "${(b / 1_000_000).coerceAtLeast(1)} MB"
    }
}
