package com.anuj.obsidian

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavBarCollapseUnitTest {

    @Test
    fun accumulatesScrollUntilThresholdThenCollapses() {
        var state = NavBarCollapseScrollResult(false, 0f)
        state = advanceNavBarCollapseScroll(state.isCollapsed, state.accumulatorPx, -10f, 24f)
        assertFalse(state.isCollapsed)
        assertEquals(-10f, state.accumulatorPx, 0.001f)

        state = advanceNavBarCollapseScroll(state.isCollapsed, state.accumulatorPx, -14f, 24f)
        assertTrue(state.isCollapsed)
        assertEquals(0f, state.accumulatorPx, 0.001f)
    }

    @Test
    fun directionReversalResetsResidualAccumulator() {
        var state = NavBarCollapseScrollResult(false, 0f)
        state = advanceNavBarCollapseScroll(state.isCollapsed, state.accumulatorPx, -20f, 24f)
        assertFalse(state.isCollapsed)
        state = advanceNavBarCollapseScroll(state.isCollapsed, state.accumulatorPx, 10f, 24f)
        assertFalse(state.isCollapsed)
        assertEquals(0f, state.accumulatorPx, 0.001f)
        state = advanceNavBarCollapseScroll(state.isCollapsed, state.accumulatorPx, -20f, 24f)
        assertFalse(state.isCollapsed)
        assertEquals(-20f, state.accumulatorPx, 0.001f)
    }

    @Test
    fun scrollingUpWhileExpandedNeverCollapses() {
        var state = NavBarCollapseScrollResult(false, 0f)
        repeat(5) {
            state = advanceNavBarCollapseScroll(state.isCollapsed, state.accumulatorPx, 40f, 24f)
            assertFalse(state.isCollapsed)
            assertEquals(0f, state.accumulatorPx, 0.001f)
        }
    }

    @Test
    fun scrollingDownWhileCollapsedStaysCollapsed() {
        var state = NavBarCollapseScrollResult(true, 0f)
        repeat(5) {
            state = advanceNavBarCollapseScroll(state.isCollapsed, state.accumulatorPx, -40f, 24f)
            assertTrue(state.isCollapsed)
            assertEquals(0f, state.accumulatorPx, 0.001f)
        }
    }

    @Test
    fun collapsedScrollingUpExpandsAtThreshold() {
        var state = NavBarCollapseScrollResult(true, 0f)
        state = advanceNavBarCollapseScroll(state.isCollapsed, state.accumulatorPx, 12f, 24f)
        assertTrue(state.isCollapsed)
        assertEquals(12f, state.accumulatorPx, 0.001f)
        state = advanceNavBarCollapseScroll(state.isCollapsed, state.accumulatorPx, 12f, 24f)
        assertFalse(state.isCollapsed)
        assertEquals(0f, state.accumulatorPx, 0.001f)
    }

    @Test
    fun horizontalSwipesAndInvalidDeltasAreIgnored() {
        assertEquals(0f, navBarCollapseDeltaY(Offset(40f, 0f)), 0.001f)
        assertEquals(0f, navBarCollapseDeltaY(Offset(40f, -10f)), 0.001f)
        assertEquals(0f, navBarCollapseDeltaY(Offset(0f, Float.NaN)), 0.001f)
        assertEquals(-18f, navBarCollapseDeltaY(Offset(4f, -18f)), 0.001f)

        var state = NavBarCollapseScrollResult(false, 0f)
        state = advanceNavBarCollapseScroll(state.isCollapsed, state.accumulatorPx, 0f, 24f)
        assertFalse(state.isCollapsed)
        assertEquals(0f, state.accumulatorPx, 0.001f)
        state = advanceNavBarCollapseScroll(state.isCollapsed, state.accumulatorPx, Float.NaN, 24f)
        assertFalse(state.isCollapsed)
        assertEquals(0f, state.accumulatorPx, 0.001f)
    }

    @Test
    fun stateExpandsImmediatelyAndResetsAccumulator() {
        val state = NavBarCollapseState(24f)
        state.onVerticalScroll(-20f)
        assertFalse(state.isCollapsed)
        state.onVerticalScroll(-4f)
        assertTrue(state.isCollapsed)
        state.onVerticalScroll(30f)
        assertFalse(state.isCollapsed)
        state.onVerticalScroll(-20f)
        state.expand()
        assertFalse(state.isCollapsed)
        state.onVerticalScroll(-20f)
        assertFalse(state.isCollapsed)
    }

    @Test
    fun nonPositiveThresholdIsClampedToAtLeastOnePixel() {
        val state = NavBarCollapseState(0f)
        state.onVerticalScroll(-1f)
        assertTrue(state.isCollapsed)
    }

    @Test
    fun miniPlayerCollapseTargetIsDisabledOnExpandedLayout() {
        assertEquals(0f, miniPlayerDockCollapseTarget(isDockCollapsed = true, isExpandedLayout = true), 0.001f)
        assertEquals(0f, miniPlayerDockCollapseTarget(isDockCollapsed = false, isExpandedLayout = false), 0.001f)
        assertEquals(1f, miniPlayerDockCollapseTarget(isDockCollapsed = true, isExpandedLayout = false), 0.001f)
    }

    @Test
    fun miniPlayerCollapseTranslationAndReserveClampInputs() {
        assertEquals(0f, miniPlayerDockCollapseTranslationPx(Float.NaN, 74f), 0.001f)
        assertEquals(0f, miniPlayerDockCollapseTranslationPx(1f, Float.POSITIVE_INFINITY), 0.001f)
        assertEquals(37f, miniPlayerDockCollapseTranslationPx(0.5f, 74f), 0.001f)
        assertEquals(74f, miniPlayerDockCollapseTranslationPx(1.5f, 74f), 0.001f)
        assertEquals(0f, miniPlayerDockCollapseReserveDp(0f), 0.001f)
        assertEquals(68f, miniPlayerDockCollapseReserveDp(1.5f), 0.001f)
    }

    @Test
    fun collapsedMiniPlayerCardStopsBeforeSearchOrb() {
        val screenWidthDp = 400f
        val reserve = miniPlayerDockCollapseReserveDp(1f)
        // MiniPlayerBar adds 12dp horizontal padding inside the reserved-end slot.
        val cardRight = screenWidthDp - reserve - 12f
        // Nav row end padding 14dp + 56dp orb.
        val orbLeft = screenWidthDp - 14f - 56f
        assertEquals(10f, orbLeft - cardRight, 0.001f)
        assertTrue(cardRight <= orbLeft)
    }
}
