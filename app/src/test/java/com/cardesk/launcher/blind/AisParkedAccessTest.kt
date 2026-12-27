package com.cardesk.launcher.blind

import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AisParkedAccessTest {
    @get:Rule val folder = TemporaryFolder()
    private var now = 1000L
    private var target = true
    private var evidence = AisParkedEvidence(7, 850, 990, 'P', AroundObservation.HIDDEN, true, 200, 980)
    private var calls = 0
    private var returns = 0
    private var owns = true
    private var handback = true
    private var onReserve: () -> Unit = {}
    private val authority = AisAuthority {
        calls++
        onReserve()
        object : AisAuthority.Grant {
            override fun stillOwned() = owns
            override fun returnConfirmed(): Boolean { returns++; return handback }
        }
    }
    private fun access(port: AisAuthority? = authority) =
        AisParkedAccess.verified({ target }, { evidence }, { now }, port)

    @Test fun lateFrameFromClosedLeaseCannotRenderAfterSameSlotAndSequenceReopen() {
        // Same process, OEM evidence epoch, camera mask, slot and first sequence.
        // The old and new binders own separate receiver/ACK queues and leases.
        val access = checkNotNull(access())
        val oldLease = access.newLease()
        val newLease = access.newLease()
        fun receiver() = AisSlotReceiver(ByteBuffer.allocate(AisFrames.BYTES).asReadOnlyBuffer())
        val oldRx = receiver()
        val newRx = receiver()
        assertTrue(oldLease.acquire())
        assertTrue(oldLease.parkedAndClear())
        assertTrue(oldLease.releaseConfirmed())
        assertTrue(newLease.acquire())
        val acks = mutableListOf<String>()
        val shown = mutableListOf<String>()
        fun deliver(tag: String, rx: AisSlotReceiver, lease: AisSession.Lease) {
            rx.receive(0, 1L, AisWire.BOTH, { if (lease.parkedAndClear()) AisWire.BOTH else null },
                { _, _ -> acks.add(tag); true }) { _, _ -> shown.add(tag) }
        }
        deliver("old", oldRx, oldLease) // delayed receipt in the old binding
        deliver("new", newRx, newLease)
        assertEquals(listOf("old", "new"), acks)
        assertEquals(listOf("new"), shown)
        assertFalse(oldLease.releaseConfirmed()) // a stale receipt cannot return the new lease
        assertTrue(newLease.parkedAndClear())
        assertTrue(newLease.releaseConfirmed())
        assertEquals(2, calls)
        assertEquals(2, returns)
    }

    @Test fun passiveObservationNeverCreatesAnAuthority() {
        assertNull(access(null))
        val ui = "ComponentInfo{com.cardesk.launcher/.MainActivity}"
        assertEquals(AroundObservation.HIDDEN, AroundObservation.fromComponents("0", ui, ui))
        assertEquals(AroundObservation.VISIBLE, AroundObservation.fromComponents("0", ui, "com.leapmotor.cameraaround/.CamActivity"))
        assertEquals(AroundObservation.VISIBLE, AroundObservation.fromComponents(null, "com.leapmotor.fct/.Other", null))
        assertEquals(AroundObservation.VISIBLE, AroundObservation.fromComponents("1", null, null))
        for (bad in listOf(null, "", "Permission Denial", "null", "ComponentInfo{}", "DUMP TIMEOUT"))
            assertEquals(AroundObservation.UNKNOWN, AroundObservation.fromComponents("0", ui, bad))
        assertEquals(AroundObservation.UNKNOWN, AroundObservation.fromComponents(null, ui, ui))
    }

    private fun stablePark(feed: AisParkedObservations) {
        val ui = "com.cardesk.launcher/.Main"
        repeat(3) { i ->
            if (i > 0) now += 350
            feed.gear('P', 'P', now)
            feed.around("0", ui, ui, now)
            feed.recorder(true, now)
        }
    }

    @Test fun eventFeedRemembersBriefReverseAndIgnoresReplayedClear() {
        val feed = AisParkedObservations { now }
        val ui = "com.cardesk.launcher/.Main"
        stablePark(feed)
        val lease = AisParkedAccess.verified({ true }, feed::snapshot, { now }, authority)!!.newLease()
        assertTrue(lease.acquire())
        assertTrue(lease.parkedAndClear())
        feed.gear('P', 'R', ++now) // R vetoes the otherwise credible P
        feed.gear('P', null, now) // cannot undo same-stamp veto
        assertNull(feed.snapshot())
        ++now
        stablePark(feed)
        assertNotNull(feed.snapshot())
        assertFalse(lease.parkedAndClear()) // ABA occurred entirely between lease polls
        assertTrue(lease.releaseConfirmed())
        feed.invalidate()
        feed.around("0", ui, ui, now - 2)
        assertNull(feed.snapshot())
    }

    @Test fun eventFeedDoesNotBridgeSilentGapsWithNewSamples() {
        val feed = AisParkedObservations { now }
        val ui = "com.cardesk.launcher/.Main"
        stablePark(feed)
        val first = feed.snapshot()!!
        now += AisParkedEvidence.MAX_AGE_MS + 1
        assertFalse(first.allows(now))
        stablePark(feed)
        val second = feed.snapshot()!!
        assertTrue(second.allows(now))
        assertNotEquals(first.epoch, second.epoch)
        feed.recorder(true, now + 1)
        assertNull(feed.snapshot())
    }

    @Test fun receiptGapAndDelayedEventsAfterResetDoNotRegrant() {
        val feed = AisParkedObservations { now }
        val ui = "com.cardesk.launcher/.Main"
        fun sample(stamp: Long) {
            feed.gear('P', null, stamp); feed.around("0", ui, ui, stamp); feed.recorder(true, stamp)
        }
        stablePark(feed)
        val first = feed.snapshot()!!
        now += 501
        sample(now - 100) // new evidence, but the previous one already expired at receipt
        assertNull(feed.snapshot())
        stablePark(feed)
        assertNotEquals(first.epoch, feed.snapshot()!!.epoch)
        feed.invalidate()
        sample(now - 1) // collected before disconnection, delivered afterwards
        assertNull(feed.snapshot())
        ++now
        stablePark(feed)
        assertTrue(feed.snapshot()!!.allows(now))
    }

    @Test fun singleParkSampleOrStaticCacheIsNotStablePark() {
        val feed = AisParkedObservations { now }
        val ui = "com.cardesk.launcher/.Main"
        val first = now
        fun sample(stamp: Long) {
            feed.gear('P', 'P', stamp); feed.around("0", ui, ui, stamp); feed.recorder(true, stamp)
        }
        sample(first)
        assertNull(feed.snapshot())
        now += 350
        sample(first)
        assertNull(feed.snapshot())
        sample(now)
        assertNull(feed.snapshot())
        now += 350
        sample(now)
        assertTrue(feed.snapshot()!!.allows(now))
    }

    @Test fun lossDuringReadSuppressesFrameAndReturnsOnlyAfterClose() {
        val marker = File(folder.root, "pending")
        val slot = ByteBuffer.allocate(AisFrames.BYTES)
        val frames = AisFrames(slot, slot.asReadOnlyBuffer())
        val events = mutableListOf<String>()
        val port = AisAuthority {
            events.add("grant")
            object : AisAuthority.Grant {
                override fun stillOwned() = owns
                override fun returnConfirmed(): Boolean { events.add("returned"); return true }
            }
        }
        val engine = object : AisSession.Engine {
            override fun create(): Long { events.add("create"); return 1L }
            override fun status(handle: Long) = 0
            override fun read(handle: Long, index: Int, receive: (Int, ByteBuffer) -> Unit): Int {
                events.add("read")
                owns = false
                receive(index, ByteBuffer.allocate(AisFrames.SOURCE_BYTES))
                return 0
            }
            override fun close(handle: Long): Int { events.add("close"); return 0 }
        }
        val end = AisSession(marker, engine).run(access(port)!!.newLease(), frames, { true }) { _, _ -> events.add("display") }
        assertEquals(AisSession.End.STOPPED, end)
        assertEquals(listOf("grant", "create", "read", "close", "returned"), events)
        assertFalse(marker.exists())
    }

    @Test fun everyVetoBlocksBeforeContactingOwner() {
        val good = evidence
        for (bad in listOf(good.copy(confirmedGear = 'R'), good.copy(confirmedGear = null),
                good.copy(confirmedGear = 'D'),
                good.copy(recorderIdle = null), good.copy(recorderIdle = false),
                good.copy(around = AroundObservation.UNKNOWN), good.copy(around = AroundObservation.VISIBLE),
                good.copy(oldestMs = 499), good.copy(newestMs = 1001),
                good.copy(oldestMs = 991), good.copy(epoch = -1), good.copy(parkedSinceMs = 281), good.copy(gearObservedMs = 1001))) {
            evidence = bad
            assertFalse(access()!!.newLease().acquire())
        }
        evidence = good
        target = false
        assertFalse(access()!!.newLease().acquire())
        assertEquals(0, calls)
    }

    @Test fun revocationDuringGrantCannotRearmEvenAfterSignalsRecover() {
        val lease = access()!!.newLease()
        onReserve = { evidence = evidence.copy(epoch = evidence.epoch + 1) }
        assertTrue(lease.acquire()) // accepted token still requires explicit handback
        assertFalse(lease.parkedAndClear())
        evidence = evidence.copy(epoch = 7)
        assertFalse(lease.parkedAndClear())
        assertTrue(lease.releaseConfirmed())
        assertFalse(lease.releaseConfirmed())
        assertEquals(1, returns)
    }

    @Test fun asynchronousVetoIsStickyAndReclaimRequiresANewClick() {
        val lease = access()!!.newLease()
        assertTrue(lease.acquire())
        assertTrue(lease.parkedAndClear())
        owns = false
        assertFalse(lease.parkedAndClear())
        owns = true
        assertFalse(lease.parkedAndClear())
        assertThrows(IllegalStateException::class.java) { lease.acquire() }
        assertTrue(lease.releaseConfirmed())
        assertFalse(lease.parkedAndClear())
    }

    @Test fun expiryBetweenPollsAndReleaseUncertaintyAreNotSuccess() {
        val lease = access()!!.newLease()
        assertTrue(lease.acquire())
        now += 501
        assertFalse(lease.parkedAndClear())
        handback = false
        assertFalse(lease.releaseConfirmed())
        assertFalse(lease.parkedAndClear())
    }

    @Test fun realSessionPreservesMarkerOnUncertainClaimOrReturn() {
        val marker = File(folder.root, "pending")
        val slot = ByteBuffer.allocate(AisFrames.BYTES)
        val frames = AisFrames(slot, slot.asReadOnlyBuffer())
        val engine = object : AisSession.Engine {
            override fun create(): Long = error("revoked lease reached native create")
            override fun status(handle: Long) = error("unexpected")
            override fun read(handle: Long, index: Int, receive: (Int, ByteBuffer) -> Unit) = error("unexpected")
            override fun close(handle: Long) = error("unexpected")
        }
        val session = AisSession(marker, engine)
        fun run(port: AisAuthority) = session.run(access(port)!!.newLease(), frames, { true }) { _, _ -> }
        assertEquals(AisSession.End.BLOCKED, run(AisAuthority { null }))
        assertFalse(marker.exists())
        onReserve = { evidence = evidence.copy(epoch = 8) }
        assertEquals(AisSession.End.BLOCKED, run(authority))
        assertEquals(1, returns)
        assertFalse(marker.exists())
        onReserve = { evidence = evidence.copy(epoch = 9) }
        handback = false
        assertEquals(AisSession.End.UNCONFIRMED, run(authority))
        assertTrue(marker.exists())
        val previous = calls
        assertEquals(AisSession.End.BLOCKED, run(authority))
        assertEquals(previous, calls)
        val another = AisSession(File(folder.root, "unknown"), engine)
        val unknown = access(AisAuthority { throw IllegalStateException("grant disposition unknown") })!!.newLease()
        assertEquals(AisSession.End.UNCONFIRMED, another.run(unknown, frames, { true }) { _, _ -> })
        assertTrue(File(folder.root, "unknown").exists())
    }
}
