package com.cardesk.launcher.ui.map

import com.cardesk.launcher.core.MapModeChoice
import com.cardesk.launcher.ui.pip.ForwardGesture
import com.cardesk.launcher.ui.pip.TouchScale
import org.junit.Assert.*
import org.junit.Test

class MapSlotContractTest {
    @Test fun oldProbeCannotWakeReusedPackageOrClearNewProbe() {
        val owner = MapSlotEpoch(); val a = owner.beginProbe()!!
        owner.renew(); owner.renew() // A → B → A, not the original A.
        val live = owner.beginProbe()!!
        assertFalse(owner.finishProbe(a)); assertNull(owner.beginProbe()); assertTrue(owner.finishProbe(live))
    }
    @Test fun duplicateCompletionDoesNotStealNextProbeWithinSameSession() {
        val o = MapSlotEpoch(); val p = o.beginProbe()!!
        assertTrue(o.finishProbe(p)); val next = o.beginProbe()!!
        assertFalse(o.finishProbe(p)); assertTrue(o.finishProbe(next))
    }
    @Test fun releaseDropsPendingHomeRetryAndProbe() {
        val o = MapSlotEpoch(); val delayedShot = o.current; val home = o.armHome(); val p = o.beginProbe()!!
        o.renew()
        assertNotSame(delayedShot, o.current); assertFalse(o.takeHome(home)); assertFalse(o.finishProbe(p))
    }
    @Test fun homeIsSameSessionAndOnceOnly() {
        val o = MapSlotEpoch()
        val t = o.armHome(); assertTrue(o.hasHome()); assertTrue(o.takeHome(t)); assertFalse(o.takeHome(t))
    }
    @Test fun oldHomeCannotDisarmNewHome() {
        val o = MapSlotEpoch(); val old = o.armHome(); o.renew(); val fresh = o.armHome()
        assertFalse(o.takeHome(old)); assertTrue(o.hasHome()); assertTrue(o.takeHome(fresh))
    }
    @Test fun supersededTapCannotConsumeNewColdReturnTicket() {
        val o = MapSlotEpoch(); val old = o.armHome(); val fresh = o.armHome()
        assertFalse(o.takeHome(old)); assertTrue(o.takeHome(fresh))
    }
    @Test fun modesAreExplicitAndDefaultToFloat() {
        assertEquals("embed", MapModeChoice.normalized("embed"))
        for (v in listOf("", "pip", null, "EMBED", "other")) assertEquals("float", MapModeChoice.normalized(v))
    }
    @Test fun failedDownDoesNotConsumeOrForwardOrphanMove() {
        val g = ForwardGesture()
        assertFalse(g.forward(true, false) { false }); assertFalse(g.forward(false, false) { error("orphan") })
    }
    @Test fun cancellationOrFailedMoveEndsGesture() {
        val g = ForwardGesture()
        assertTrue(g.forward(true, false) { true }); assertFalse(g.forward(false, false) { false })
        assertFalse(g.forward(false, true) { error("orphan") })
        assertTrue(g.forward(true, false) { true }); assertTrue(g.forward(false, true) { true })
        assertFalse(g.forward(false, false) { error("orphan") })
    }
    @Test fun releasedHostCannotReplayOldUpIntoNewSurface() {
        val g = ForwardGesture(); g.forward(true, false) { true }; g.reset()
        assertFalse(g.forward(false, true) { error("late up") }); assertTrue(g.forward(true, false) { true })
    }
    @Test fun embedNeedsEveryGrantAndRealWindowObservation() {
        assertTrue(MapRoutePolicy.mayOffer(30, true, true, true))
        assertFalse(MapRoutePolicy.mayOffer(28, true, true, true))
        assertFalse(MapRoutePolicy.mayOffer(30, false, true, true))
        assertFalse(MapRoutePolicy.mayOffer(30, true, false, true))
        assertFalse(MapRoutePolicy.mayOffer(30, true, true, false))
    }
    @Test fun expiredColdStartOrOtherForegroundNeverGetsHome() {
        assertTrue(MapRoutePolicy.mayReturn(2200, 3500, true, true, true))
        assertFalse(MapRoutePolicy.mayReturn(3501, 3500, true, true, true))
        assertFalse(MapRoutePolicy.mayReturn(2200, 3500, false, true, true))
        assertFalse(MapRoutePolicy.mayReturn(2200, 3500, true, false, true))
        assertFalse(MapRoutePolicy.mayReturn(2200, 3500, true, true, false))
    }
    @Test fun unknownWindowCannotClearOemTakeoverOrRefront() {
        val home = MapWindowPolicy.Layer("desktop", true, true, 1, true)
        val panel = MapWindowPolicy.Layer("vendor.carcontrol", false, false, 4, true)
        assertTrue(MapWindowPolicy.centerClear(listOf(home), "desktop", "map"))
        assertFalse(MapWindowPolicy.centerClear(listOf(panel, home), "desktop", "map"))
        assertFalse(MapWindowPolicy.centerClear(null, "desktop", "map"))
        assertFalse(MapWindowPolicy.centerClear(listOf(panel.copy(owner = null), home), "desktop", "map"))
        assertFalse(MapWindowPolicy.centerClear(listOf(home.copy(focused = false)), "desktop", "map"))
    }
    @Test fun onlyExactMapCardMayCoverItsDesktop() {
        val home = MapWindowPolicy.Layer("desktop", true, true, 1, true)
        val card = MapWindowPolicy.Layer("map", true, false, 3, true, true)
        assertTrue(MapWindowPolicy.centerClear(listOf(card, home), "desktop", "map"))
        assertFalse(MapWindowPolicy.centerClear(listOf(card.copy(exactCard = false), home), "desktop", "map"))
    }
    @Test fun centerMapIsNotInstrumentProofAndExpiredOrFailedSamplesAreUnknown() {
        val center = ScopedObservation(0, 500L, listOf(MapWindowPolicy.Layer("map", true, true, 1)))
        assertNull(center.on(3, 800))
        val good = ScopedObservation(3, 500L, listOf(MapWindowPolicy.Layer("map", true, false, 1, coversArea = true)))
        assertNull(MapWindowPolicy.instrumentOwner(listOf(MapWindowPolicy.Layer("map", true, false, 1)), "desktop", false))
        assertEquals("map", MapWindowPolicy.instrumentOwner(good.on(3, 800), "desktop", false))
        assertNull(MapWindowPolicy.instrumentOwner(good.on(3, 1501), "desktop", false))
        assertNull(MapWindowPolicy.instrumentOwner(null, "desktop", false))
        assertNull(MapWindowPolicy.instrumentOwner(listOf(MapWindowPolicy.Layer("oem", false, false, 5),
            MapWindowPolicy.Layer("map", true, false, 1)), "desktop", false))
    }
    @Test fun removedOrReusedScreenCannotInheritAnOldSelection() {
        val screen = Any(); val replacement = Any()
        val sel = com.cardesk.launcher.cluster.DisplayAttachment<Any>()
        assertFalse(sel.matches(3, screen)); sel.select(3, screen)
        assertTrue(sel.matches(3, screen)); assertFalse(sel.matches(4, screen)); assertFalse(sel.matches(3, replacement))
        sel.removed(3); assertFalse(sel.matches(3, screen)); assertFalse(sel.matches(3, replacement))
        sel.select(3, replacement); assertTrue(sel.matches(3, replacement))
    }
    @Test fun resizeRejectsFreshDownAndOrphanUpUntilANewGestureAfterResume() {
        val g = ForwardGesture(); g.forward(true, false) { true }; g.pause()
        assertFalse(g.forward(true, false) { error("drag down") }); assertFalse(g.forward(false, true) { error("drag up") })
        g.resume(); assertFalse(g.forward(false, false) { error("drag tail") })
        assertTrue(g.forward(true, false) { true })
    }
    @Test fun originalNonFocusablePanelEdgeAndUnknownAreNotLost() {
        val key = com.cardesk.launcher.vehicle.leap.OemPanelKeyEvidence()
        assertFalse(key.observe(0, 10)); assertTrue(key.observe(1, 810))
        assertTrue(key.holds(811)); assertFalse(key.observe(1, 1610))
        assertFalse(key.observe(null, 2410)); assertEquals(1, key.value); assertTrue(key.unknown)
        assertTrue(key.holds(30_000)); assertFalse(key.observe(0, 400)) // an old sample cannot clear the known edge
        assertTrue(key.holds(30_000)); assertFalse(key.observe(0, 30_001)); assertFalse(key.holds(30_002))
        assertTrue(key.observe(2, 31_000))
        assertTrue(key.observe(3, 32_000)); assertFalse(key.observe(3, 32_800))
    }
    @Test fun observedSteadyKeyUsesOriginalEightSecondBound() {
        val key = com.cardesk.launcher.vehicle.leap.OemPanelKeyEvidence()
        assertTrue(key.observe(1, 1000)); assertFalse(key.observe(1, 9000))
        assertFalse(key.holds(9000)); assertFalse(key.observe(null, 9800))
        assertTrue(key.holds(9801))
    }
    @Test fun independentAxesAndInvalidGeometry() {
        assertEquals(TouchScale(.5f, 3f), TouchScale.between(400, 200, 200, 600))
        assertEquals(TouchScale(1f, 1f), TouchScale.between(400, 200, 400, 200))
        assertNull(TouchScale.between(0, 100, 200, 300)); assertNull(TouchScale.between(2, 1, 1, -1))
    }
}
