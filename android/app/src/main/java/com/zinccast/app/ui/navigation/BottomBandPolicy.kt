package com.zinccast.app.ui.navigation

/**
 * How the bottom controls share one band (upgrade plan R-02): the corner trigger, the music mini
 * player and the Cast Dock. Pure, so the rules are unit-tested.
 *
 * - An idle Dock ("Choose a TV", "Looking for TVs…", or a connected TV with nothing casting) folds into
 *   a TV button on the mini player while music is shown, instead of a second floating row.
 * - On wide-enough portrait screens the trigger sits in the same row as the topmost control (band),
 *   instead of floating above it; the mini player then drops Next (it stays in Now playing and the
 *   notification) so the title keeps room.
 * - Narrow screens keep the trigger above the controls (the title would be unreadable).
 */
object BottomBandPolicy {

    /** Below this width the trigger floats above the controls (a 360 dp title would get ~84 dp). */
    const val MIN_BAND_WIDTH_DP = 380

    data class Input(
        val widthDp: Int,
        /** Landscape/tablet rail: no corner trigger at all. */
        val railMode: Boolean,
        /** The trigger is shown (not Settings, no keyboard, no photo viewer). */
        val triggerOn: Boolean,
        /** The bottom stack is shown on this screen (not Browser/Settings, no keyboard). */
        val stackOn: Boolean,
        val miniShown: Boolean,
        /** Dock has nothing live to show: no TV, looking, or connected but not casting. */
        val dockIdle: Boolean,
    )

    data class Plan(
        /** Show the Cast Dock row. */
        val showDock: Boolean,
        /** Show the TV button inside the mini player. */
        val castInMini: Boolean,
        /** Trigger shares the row of the topmost control. */
        val band: Boolean,
        /** Mini player hides Next to keep the title readable beside the trigger. */
        val hideNext: Boolean,
    )

    fun plan(i: Input): Plan {
        val castInMini = i.miniShown && i.dockIdle
        val band = i.stackOn && i.triggerOn && !i.railMode && i.widthDp >= MIN_BAND_WIDTH_DP
        return Plan(
            showDock = !castInMini,
            castInMini = castInMini,
            band = band,
            hideNext = band && i.miniShown,
        )
    }

    /**
     * Bottom inset a destination needs so its last item clears the controls.
     * [stackPx] = visible stack height (0 when hidden), [systemPx] = system bar / keyboard inset,
     * [triggerBandPx] = trigger's own row (gap + diameter + gap), used when it floats above the stack.
     */
    fun contentInset(plan: Plan, i: Input, stackPx: Int, systemPx: Int, triggerBandPx: Int): Int {
        val base = if (i.stackOn) stackPx else systemPx
        val trigger = if (i.railMode || !i.triggerOn || plan.band) 0 else triggerBandPx
        return base + trigger
    }
}
