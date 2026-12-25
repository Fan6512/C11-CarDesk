package com.cardesk.launcher.blind

import com.cardesk.launcher.core.perm.PermId
import com.cardesk.launcher.core.perm.PermItemStatus
import org.junit.Assert.*
import org.junit.Test

class BlindPermissionProjectionTest {
    private val plan = BlindSourcePlan.resolve(BlindSourcePlan.DeviceInfo(
        28, "qti/msmnile_gvmq/msmnile_gvmq:9/BUILD/05191111:user/test-keys",
        listOf("arm64-v8a"), confirmedC11 = true,
    ))

    @Test
    fun `uses only requested fresh same UID facts never implies source authorization`() {
        val snapshot = listOf(PermItemStatus(PermId.OVERLAY, true), PermItemStatus(PermId.ACCESSIBILITY, false))
        val view = BlindPermissionProjection.project(plan, true, true, true, snapshot)
        assertEquals(BlindPermissionProjection.State.REUSABLE, view.overlay)
        assertEquals(BlindPermissionProjection.State.EXPLICIT_AUTHORIZATION_REQUIRED, view.accessibility)
        assertEquals(BlindPermissionProjection.State.REVIEW_REQUIRED, view.vpn)
        assertEquals(BlindPermissionProjection.State.REVIEW_REQUIRED, view.oemSource)
        assertFalse(view.ready)
        val embedded = BlindPermissionProjection.project(plan, false, false, false, snapshot)
        assertEquals(BlindPermissionProjection.State.NOT_REQUIRED, embedded.overlay)
        assertEquals(BlindPermissionProjection.State.NOT_REQUIRED, embedded.accessibility)
    }

    @Test
    fun `missing stale ambiguous and unconfirmed probes stay unknown`() {
        val good = PermItemStatus(PermId.OVERLAY, true)
        for (items in listOf(emptyList(), listOf(good, good), listOf(good.copy(unconfirmed = true)))) {
            assertEquals(BlindPermissionProjection.State.UNKNOWN,
                BlindPermissionProjection.project(plan, true, false, true, items).overlay)
        }
        assertEquals(BlindPermissionProjection.State.UNKNOWN,
            BlindPermissionProjection.project(plan, true, false, false, listOf(good)).overlay)
        val ring = BlindSourcePlan.resolve(BlindSourcePlan.DeviceInfo(
            28, "qti/msmnile_gvmq/msmnile_gvmq:9/BUILD/05190955:user/test-keys",
            listOf("arm64-v8a"), confirmedC11 = true,
        ))
        assertEquals(BlindPermissionProjection.State.NOT_REQUIRED,
            BlindPermissionProjection.project(ring, false, false, false, emptyList()).vpn)
        assertFalse(BlindPermissionProjection.project(ring, false, false, false, emptyList()).ready)
    }
}
