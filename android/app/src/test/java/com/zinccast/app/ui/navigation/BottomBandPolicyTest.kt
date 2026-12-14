package com.zinccast.app.ui.navigation

import com.zinccast.app.ui.navigation.BottomBandPolicy.Input
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BottomBandPolicyTest {

    private fun input(
        widthDp: Int = 392,
        railMode: Boolean = false,
        triggerOn: Boolean = true,
        stackOn: Boolean = true,
        miniShown: Boolean = true,
        dockIdle: Boolean = true,
    ) = Input(widthDp, railMode, triggerOn, stackOn, miniShown, dockIdle)

    @Test
    fun `idle dock folds into the mini player and the trigger shares its row`() {
        val p = BottomBandPolicy.plan(input())
        assertTrue(p.castInMini)
        assertFalse(p.showDock)
        assertTrue(p.band)
        assertTrue(p.hideNext)
    }

    @Test
    fun `a live dock stays visible beside the mini player`() {
        val p = BottomBandPolicy.plan(input(dockIdle = false))
        assertFalse(p.castInMini)
        assertTrue(p.showDock)
        assertTrue(p.band)
    }

    @Test
    fun `without music the dock shows and Next is not touched`() {
        val p = BottomBandPolicy.plan(input(miniShown = false))
        assertTrue(p.showDock)
        assertFalse(p.castInMini)
        assertTrue(p.band)
        assertFalse(p.hideNext)
    }

    @Test
    fun `narrow screens keep the trigger above the controls and keep Next`() {
        val p = BottomBandPolicy.plan(input(widthDp = BottomBandPolicy.MIN_BAND_WIDTH_DP - 1))
        assertFalse(p.band)
        assertFalse(p.hideNext)
        assertTrue(p.castInMini) // the dock row still folds away
        assertTrue(BottomBandPolicy.plan(input(widthDp = BottomBandPolicy.MIN_BAND_WIDTH_DP)).band)
    }

    @Test
    fun `no band in rail mode, without the trigger, or when the stack is hidden`() {
        assertFalse(BottomBandPolicy.plan(input(railMode = true)).band)
        assertFalse(BottomBandPolicy.plan(input(triggerOn = false)).band)
        assertFalse(BottomBandPolicy.plan(input(stackOn = false)).band)
        assertFalse(BottomBandPolicy.plan(input(stackOn = false)).hideNext)
    }

    @Test
    fun `content inset adds the trigger row only when the trigger floats above`() {
        val band = input()
        assertEquals(200, BottomBandPolicy.contentInset(BottomBandPolicy.plan(band), band, 200, 48, 80))
        val narrow = input(widthDp = 360)
        assertEquals(280, BottomBandPolicy.contentInset(BottomBandPolicy.plan(narrow), narrow, 200, 48, 80))
        val hidden = input(stackOn = false)
        assertEquals(128, BottomBandPolicy.contentInset(BottomBandPolicy.plan(hidden), hidden, 0, 48, 80))
        val rail = input(railMode = true)
        assertEquals(200, BottomBandPolicy.contentInset(BottomBandPolicy.plan(rail), rail, 200, 48, 80))
    }
}
