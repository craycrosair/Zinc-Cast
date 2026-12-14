package com.zinccast.app.ui.sheets

import android.content.Context
import android.content.ContextWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.ViewCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.zinccast.app.R
import com.zinccast.app.core.queue.MediaQueue
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.core.queue.QueueLoad
import com.zinccast.app.core.queue.QueueOps
import com.zinccast.app.core.queue.QueueResult
import com.zinccast.app.core.queue.QueueStore
import com.zinccast.app.core.queue.RepeatMode
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Queue sheet for a persistent [QueueStore] (e.g. Videos queue).
 * Observes [QueueStore.state] and [QueueStore.saveFailed] only while showing.
 */
class QueueSheet(
    context: Context,
    private val store: QueueStore,
    private val actions: Actions,
) : ZincSheet(context, "${store.kind.label} queue", "") {

    interface Actions {
        fun playOnPhone()
        fun cast(item: QueueItem)
        fun selectedTvName(): String?
    }

    private var collectScope: CoroutineScope? = null
    private var confirmingClear = false
    private var inlineMessage: String? = null
    private var lastRenderKey: RenderKey? = null

    private val ownerLifecycle: Lifecycle? = findLifecycleOwner(context)?.lifecycle
    private var observerRegistered = false
    private val ownerObserver = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_DESTROY) {
            cancelCollection()
            unregisterOwnerObserver()
        }
    }

    init {
        render(store.state.value, store.saveFailed.value)
    }

    override fun onStart() {
        super.onStart()
        if (ownerLifecycle?.currentState == Lifecycle.State.DESTROYED) {
            cancelCollection()
            unregisterOwnerObserver()
            return
        }
        registerOwnerObserver()
        render(store.state.value, store.saveFailed.value)
        cancelCollection()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        collectScope = scope
        scope.launch {
            combine(store.state, store.saveFailed) { load, saveFailed -> load to saveFailed }
                .collect { (load, saveFailed) -> render(load, saveFailed) }
        }
    }

    override fun onStop() {
        cancelCollection()
        super.onStop()
    }

    override fun onDismissed() {
        rowMenu?.dismiss()
        cancelCollection()
        unregisterOwnerObserver()
        super.onDismissed()
    }

    private fun registerOwnerObserver() {
        val lifecycle = ownerLifecycle ?: return
        if (!observerRegistered && lifecycle.currentState != Lifecycle.State.DESTROYED) {
            lifecycle.addObserver(ownerObserver)
            observerRegistered = true
        }
    }

    private fun unregisterOwnerObserver() {
        if (observerRegistered) {
            ownerLifecycle?.removeObserver(ownerObserver)
            observerRegistered = false
        }
    }

    private fun cancelCollection() {
        collectScope?.cancel()
        collectScope = null
    }

    private var rowMenu: PopupMenu? = null

    private fun mutate(op: (MediaQueue) -> QueueResult) {
        val prevMessage = inlineMessage
        val reason = store.update(op)
        inlineMessage = when (reason) {
            QueueResult.Reason.QUEUE_FULL -> "Queue is full (2,000 ${queueItemNoun()})"
            QueueResult.Reason.LOAD_FAILED -> "Couldn't load your queue"
            else -> null
        }
        if (inlineMessage != null || prevMessage != inlineMessage) {
            render(store.state.value, store.saveFailed.value)
        }
    }

    private fun render(load: QueueLoad, saveFailed: Boolean) {
        if (load !is QueueLoad.Ready) {
            confirmingClear = false
            inlineMessage = null
        } else if (load.queue.isEmpty) {
            confirmingClear = false
        }
        val key = renderKey(load, saveFailed)
        if (key == lastRenderKey) return
        lastRenderKey = key

        rowMenu?.dismiss() // its row is about to be replaced
        body.removeAllViews()
        when (load) {
            is QueueLoad.Loading -> {
                setSubtitle(null)
                body.addView(
                    Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, "Loading your queue…")
                        .margins(bottom = Zui.S3)
                )
                body.addView(Zui.skeleton(ctx, 3, "Loading your queue…"))
            }
            is QueueLoad.Failed -> {
                setSubtitle(null)
                body.addView(
                    Zui.emptyState(
                        ctx,
                        R.drawable.ic_zinc_alert,
                        "Couldn't load your queue",
                        "Something went wrong while opening your saved queue.",
                        action = "Try again",
                        actionIcon = R.drawable.ic_zinc_refresh,
                        iconTint = R.color.zinc_status_danger,
                        onAction = { store.load() },
                    )
                )
            }
            is QueueLoad.Ready -> {
                val q = load.queue
                setSubtitle(
                    when (q.size) {
                        0 -> "Empty"
                        1 -> "1 item"
                        else -> "${q.size} items"
                    }
                )
                if (load.recovered) {
                    body.addView(
                        Zui.notice(
                            ctx,
                            R.drawable.ic_zinc_warn,
                            "Your queue couldn't be restored and was reset.",
                            tint = R.color.zinc_status_warning,
                            action = "OK",
                        ) { store.clearRecoveredNotice() },
                        Zui.lp().apply { bottomMargin = Zui.dp(ctx, Zui.S3) },
                    )
                }
                if (saveFailed) {
                    body.addView(
                        Zui.text(ctx, ZType.META, R.color.zinc_status_warning, "Couldn't save the latest change.")
                            .apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
                            .margins(bottom = Zui.S2)
                    )
                }
                inlineMessage?.let { msg ->
                    body.addView(
                        Zui.text(ctx, ZType.META, R.color.zinc_status_warning, msg)
                            .apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
                            .margins(bottom = Zui.S2)
                    )
                }
                if (q.isEmpty) {
                    val label = store.kind.label
                    val emptyHint = when (store.kind) {
                        QueueKind.MUSIC -> "Add songs with \"Add to queue\" or play an album."
                        QueueKind.VIDEOS, QueueKind.PHOTOS -> "Add ${label.lowercase()} with \"Add to $label queue\"."
                    }
                    body.addView(
                        Zui.emptyState(
                            ctx,
                            R.drawable.ic_zinc_list,
                            "Your $label queue is empty",
                            emptyHint,
                        )
                    )
                } else {
                    val shownCount = q.items.size.coerceAtMost(MAX_VISIBLE_ROWS)
                    for (index in 0 until shownCount) {
                        body.addView(queueRow(q, index, q.items[index]))
                    }
                    if (q.currentIndex >= MAX_VISIBLE_ROWS && q.currentIndex < q.items.size) {
                        body.addView(overflowLabel("…"))
                        body.addView(queueRow(q, q.currentIndex, q.items[q.currentIndex]))
                    } else {
                        val remaining = q.items.size - shownCount
                        if (remaining > 0) {
                            body.addView(overflowLabel("and $remaining more"))
                        }
                    }
                }
                if (!q.isEmpty) addFooter(q) // R-06: an empty queue shows only its empty state
            }
        }
    }

    private fun renderKey(load: QueueLoad, saveFailed: Boolean): RenderKey = when (load) {
        is QueueLoad.Loading -> RenderKey.Loading
        is QueueLoad.Failed -> RenderKey.Failed
        is QueueLoad.Ready -> RenderKey.Ready(
            items = load.queue.items,
            currentIndex = load.queue.currentIndex,
            repeat = load.queue.repeat,
            recovered = load.recovered,
            saveFailed = saveFailed,
            confirmingClear = confirmingClear,
            inlineMessage = inlineMessage,
            selectedTvName = actions.selectedTvName(),
        )
    }

    private sealed class RenderKey {
        object Loading : RenderKey()
        object Failed : RenderKey()
        data class Ready(
            val items: List<QueueItem>,
            val currentIndex: Int,
            val repeat: RepeatMode,
            val recovered: Boolean,
            val saveFailed: Boolean,
            val confirmingClear: Boolean,
            val inlineMessage: String?,
            val selectedTvName: String?,
        ) : RenderKey()
    }

    private fun queueRow(q: MediaQueue, index: Int, item: QueueItem): View {
        val displayTitle = Zui.readableName(item.title)
        val duration = if (item.durationMs > 0L) Zui.formatTime(item.durationMs) else null
        val isCurrent = index == q.currentIndex

        val infoCol = Zui.vbox(ctx).apply {
            layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(Zui.text(ctx, ZType.BODY_STRONG, value = displayTitle, lines = 2))
            if (isCurrent || duration != null) {
                addView(
                    Zui.hbox(ctx).apply {
                        if (isCurrent) {
                            addView(
                                Zui.text(ctx, ZType.MICRO, R.color.zinc_accent_text, "Now").apply {
                                    setPadding(0, 0, if (duration != null) Zui.dp(ctx, Zui.S2) else 0, 0)
                                }
                            )
                        }
                        if (duration != null) {
                            addView(Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, duration))
                        }
                    },
                    Zui.lp().apply { topMargin = Zui.dp(ctx, 2) },
                )
            }
        }

        // R-07: one ⋯ per row instead of three icons; the same actions stay direct TalkBack actions.
        val canMoveUp = index > 0
        val canMoveDown = index < q.items.lastIndex
        // Resolved by entry id when tapped: the queue may have changed since this row was drawn.
        fun moveBy(delta: Int) = mutate { cur ->
            val at = cur.items.indexOfFirst { it.entryId == item.entryId }
            if (at < 0) QueueResult.Rejected(QueueResult.Reason.NOT_FOUND) else QueueOps.move(cur, at, at + delta)
        }
        val moveUp = { moveBy(-1) }
        val moveDown = { moveBy(1) }
        val remove = { mutate { QueueOps.remove(it, item.entryId) } }
        val controls = Zui.iconButton(ctx, R.drawable.ic_zinc_more, "Options for $displayTitle") { anchor ->
            rowMenu?.dismiss()
            rowMenu = PopupMenu(ctx, anchor).apply {
                if (canMoveUp) menu.add(0, 1, 0, "Move up")
                if (canMoveDown) menu.add(0, 2, 1, "Move down")
                menu.add(0, 3, 2, "Remove")
                setOnMenuItemClickListener { mi ->
                    when (mi.itemId) { 1 -> moveUp(); 2 -> moveDown(); 3 -> remove() }
                    true
                }
                setOnDismissListener { if (rowMenu === it) rowMenu = null }
                show()
            }
        }

        return Zui.hbox(ctx).apply {
            minimumHeight = Zui.dp(ctx, 64)
            setPadding(Zui.dp(ctx, Zui.S3H), Zui.dp(ctx, 10), Zui.dp(ctx, Zui.S1), Zui.dp(ctx, 10))
            background = Zui.surface(
                ctx,
                if (isCurrent) R.color.zinc_surface_selected else R.color.zinc_surface_card,
                Zui.R_LG,
                if (isCurrent) R.color.zinc_accent_hairline else null,
            )
            addView(infoCol)
            addView(controls)
            if (canMoveUp) ViewCompat.addAccessibilityAction(this, "Move up") { _, _ -> moveUp(); true }
            if (canMoveDown) ViewCompat.addAccessibilityAction(this, "Move down") { _, _ -> moveDown(); true }
            ViewCompat.addAccessibilityAction(this, "Remove") { _, _ -> remove(); true }
            contentDescription = if (isCurrent) {
                "$displayTitle, now playing"
            } else {
                listOfNotNull(displayTitle, duration).joinToString(", ")
            }
            if (!isCurrent) {
                Zui.pressable(this, Zui.R_LG, scale = false)
                setOnClickListener { mutate { QueueOps.select(it, item.entryId) } }
            }
            layoutParams = Zui.lp().apply { bottomMargin = Zui.dp(ctx, Zui.S2) }
        }
    }

    private fun addFooter(q: MediaQueue) {
        val footer = Zui.vbox(ctx).apply {
            layoutParams = Zui.lp().apply { topMargin = Zui.dp(ctx, Zui.S4) }
        }

        val playBtn = Zui.primaryButton(ctx, "Play on this phone", R.drawable.ic_zinc_phone) {
            dismiss()
            actions.playOnPhone()
        }.apply {
            isEnabled = !q.isEmpty
            if (q.isEmpty) alpha = 0.45f
        }
        footer.addView(playBtn, Zui.lp(h = Zui.dp(ctx, 52)))

        val current = q.current
        if (actions.selectedTvName() != null && !q.isEmpty && current != null) {
            val castBtn = Zui.secondaryButton(ctx, "Cast current", R.drawable.ic_zinc_tv) {
                dismiss()
                actions.cast(current)
            }
            footer.addView(castBtn, Zui.lp(h = Zui.dp(ctx, 52)).apply { topMargin = Zui.dp(ctx, Zui.S2) })
        }

        if (confirmingClear && !q.isEmpty) {
            val itemWord = if (q.size == 1) "item" else "items"
            val confirmBox = Zui.vbox(ctx).apply {
                background = Zui.surface(ctx, R.color.zinc_surface_raised, Zui.R_LG, R.color.zinc_line_field)
                setPadding(Zui.dp(ctx, Zui.S4), Zui.dp(ctx, Zui.S3), Zui.dp(ctx, Zui.S4), Zui.dp(ctx, Zui.S3))
                addView(Zui.text(ctx, ZType.BODY_STRONG, value = "Clear all ${q.size} $itemWord?"))
                addView(
                    Zui.hbox(ctx).apply {
                        addView(
                            Zui.secondaryButton(ctx, "Cancel") {
                                confirmingClear = false
                                render(store.state.value, store.saveFailed.value)
                            },
                            Zui.lp(0, Zui.dp(ctx, 48), 1f),
                        )
                        addView(
                            Zui.secondaryButton(ctx, "Clear") {
                                confirmingClear = false
                                mutate { QueueOps.clear(it) }
                                render(store.state.value, store.saveFailed.value)
                            }.apply {
                                setTextColor(ctx.getColor(R.color.zinc_status_danger))
                            },
                            Zui.lp(0, Zui.dp(ctx, 48), 1f).apply { marginStart = Zui.dp(ctx, Zui.S2) },
                        )
                    },
                    Zui.lp().apply { topMargin = Zui.dp(ctx, Zui.S3) },
                )
            }
            footer.addView(confirmBox, Zui.lp().apply { topMargin = Zui.dp(ctx, Zui.S3) })
        } else {
            val repeatLabel = if (q.repeat == RepeatMode.ALL) "Repeat: All" else "Repeat: Off"
            val nextRepeat = if (q.repeat == RepeatMode.ALL) RepeatMode.OFF else RepeatMode.ALL
            val repeatBtn = Zui.secondaryButton(ctx, repeatLabel, R.drawable.ic_zinc_refresh) {
                mutate { QueueOps.setRepeat(it, nextRepeat) }
            }
            val clearBtn = Zui.secondaryButton(ctx, "Clear queue") {
                confirmingClear = true
                render(store.state.value, store.saveFailed.value)
            }.apply {
                isEnabled = !q.isEmpty
                if (q.isEmpty) alpha = 0.45f
            }
            footer.addView(
                Zui.hbox(ctx).apply {
                    addView(repeatBtn, Zui.lp(0, Zui.dp(ctx, 48), 1f))
                    addView(clearBtn, Zui.lp(0, Zui.dp(ctx, 48), 1f).apply { marginStart = Zui.dp(ctx, Zui.S2) })
                },
                Zui.lp().apply { topMargin = Zui.dp(ctx, Zui.S3) },
            )
        }

        body.addView(footer)
    }

    private fun queueItemNoun(): String = when (store.kind) {
        QueueKind.MUSIC -> "songs"
        QueueKind.VIDEOS -> "videos"
        QueueKind.PHOTOS -> "photos"
    }

    private fun overflowLabel(text: String): View =
        Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, text).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, Zui.dp(ctx, Zui.S2), 0, Zui.dp(ctx, Zui.S2))
        }

    private companion object {
        const val MAX_VISIBLE_ROWS = 200

        fun findLifecycleOwner(context: Context): LifecycleOwner? {
            var current: Context? = context
            while (current != null) {
                if (current is LifecycleOwner) return current
                current = (current as? ContextWrapper)?.baseContext
            }
            return null
        }
    }
}
