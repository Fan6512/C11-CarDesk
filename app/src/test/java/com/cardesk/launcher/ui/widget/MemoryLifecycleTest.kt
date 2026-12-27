package com.cardesk.launcher.ui.widget

import com.cardesk.launcher.core.LatestQueued
import org.junit.Assert.*
import org.junit.Test

class MemoryLifecycleTest {
    @Test fun latestRequestWaitsForRealReleaseEvenWithNullPlayer() {
        val fence = VideoReleaseFence()
        var starts = 0
        repeat(100) {
            val first = fence.invalidate()
            assertTrue(fence.canStart(first))
            fence.beginRelease()
            assertFalse(fence.canStart(first))
            fence.whenFree { fail("obsolete player") }
            val latest = fence.invalidate()
            fence.whenFree { starts++ }
            assertFalse(fence.canStart(latest))
            assertEquals(it, starts)
            fence.finishRelease()
            assertTrue(fence.canStart(latest))
            assertFalse(fence.canStart(first))
            assertEquals(it + 1, starts)
        }
    }

    @Test fun stopDropsDeferredStartWithoutEndingRelease() {
        val fence = VideoReleaseFence()
        val start = fence.invalidate()
        fence.beginRelease()
        fence.whenFree { fail("must not restart after stop") }
        val stop = fence.invalidate()
        fence.whenFree(null)
        assertFalse(fence.canStart(stop))
        fence.finishRelease()
        assertFalse(fence.current(start))
        assertTrue(fence.canStart(stop))
    }

    @Test fun samplerCancellationCannotOpenAnotherFlightAndStaleFinishCannotRetireNewOne() {
        val flight = VideoSampleFlight()
        repeat(100) {
            val old = requireNotNull(flight.acquire())
            assertNull(flight.acquire())
            flight.finish(old)
            val new = requireNotNull(flight.acquire())
            flight.finish(old)
            assertNull(flight.acquire())
            flight.finish(new)
        }
    }

    @Test fun hostDetachInvalidatesOldSurfaceCallbacksBeforeNextAttachment() {
        val host = VideoHostSurfaceEpoch()
        val old = host.attach()
        assertTrue(host.current(old))
        host.detach()
        assertFalse(host.current(old))
        val next = host.attach()
        assertFalse(host.current(old))
        assertTrue(host.current(next))
        host.detach()
        assertFalse(host.current(next))
    }

    @Test fun releaseCompletionAndBackgroundRetryCannotDispatchWindowUiUntilVisibleAndCurrent() {
        val fence = VideoReleaseFence()
        val start = fence.invalidate()
        fence.beginRelease()
        assertFalse(fence.permitsUi(start, visible = true, attached = true))
        var intentConsumed = false
        fence.whenFree { intentConsumed = fence.permitsUi(start, visible = false, attached = true) }
        fence.finishRelease()
        assertFalse(intentConsumed)
        assertFalse(fence.permitsUi(start, visible = true, attached = false))
        assertTrue(fence.permitsUi(start, visible = true, attached = true))
        val stop = fence.invalidate()
        assertFalse(fence.permitsUi(start, visible = true, attached = true))
        assertFalse(fence.permitsUi(stop, visible = false, attached = true))
    }

    @Test fun playerOwnershipSurvivesViewRecreationAndBlocksOnUnknownRelease() {
        val flight = VideoPlayerFlight()
        val oldView = requireNotNull(flight.acquire())
        assertNull(flight.acquire())
        flight.finish(oldView, true)
        val nextView = requireNotNull(flight.acquire())
        flight.finish(oldView, false)
        assertFalse(flight.blocked)
        assertNull(flight.acquire())
        flight.finish(nextView, false)
        assertTrue(flight.blocked)
        assertNull(flight.acquire())
    }

    @Test fun smallSamplingKeepsAspectAndNeverUpscalesOrAllocatesFullDisplay() {
        assertEquals(256 to 144, videoSampleSize(1920, 1080))
        assertEquals(81 to 144, videoSampleSize(1080, 1920))
        assertEquals(50 to 30, videoSampleSize(50, 30))
        assertEquals(256 to 1, videoSampleSize(Int.MAX_VALUE, 1))
    }

    @Test fun glassQueueRetainsOnlyLatestWaitingObjectAndDoesNotReclaimClaimedOwner() {
        data class Job(val id: Any)
        val queue = LatestQueued<Job, Any> { it.id }
        val running = Job(Any())
        assertNull(queue.replace(running))
        assertTrue(queue.claim(running.id))
        var previous: Job? = null
        repeat(1000) {
            val next = Job(Any())
            assertSame(previous, queue.replace(next))
            previous?.let { assertFalse(queue.claim(it.id)) }
            previous = next
        }
        assertSame(previous, queue.clear())
        assertFalse(queue.claim(requireNotNull(previous).id))
        assertNull(queue.clear())
    }
}
