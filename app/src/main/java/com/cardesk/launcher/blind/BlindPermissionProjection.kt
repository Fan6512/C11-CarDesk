package com.cardesk.launcher.blind

import com.cardesk.launcher.core.perm.PermId
import com.cardesk.launcher.core.perm.PermItemStatus

/**
 * Read-only projection of PermissionCenter facts for the future single-APK settings page.
 * Observations are from the desktop's own UID. No checks, permission requests, shell or
 * settings writes occur here; even a fully granted desktop snapshot does not authorize
 * capture. Actual source identity/ownership, user session and special permissions are separate.
 */
object BlindPermissionProjection {
    enum class State { NOT_REQUIRED, REUSABLE, EXPLICIT_AUTHORIZATION_REQUIRED, UNKNOWN, REVIEW_REQUIRED }

    data class View(
        val overlay: State,
        val accessibility: State,
        val vpn: State,
        val oemSource: State,
    ) {
        val ready: Boolean get() = false // No reviewed adapter exists in this candidate.
    }

    /**
     * `snapshotCurrent` must reflect a current same-UID read-only PermissionCenter check.
     * Overlay and accessibility are only requested by the eventual reviewed display/visibility path.
     * VPN is not part of the existing PermissionCenter catalogue: no inference from other grants.
     */
    fun project(
        plan: BlindSourcePlan.Plan,
        usesOverlay: Boolean,
        usesAccessibility: Boolean,
        snapshotCurrent: Boolean,
        snapshot: List<PermItemStatus>,
    ): View {
        if (!plan.matched) return View(State.NOT_REQUIRED, State.NOT_REQUIRED, State.NOT_REQUIRED, State.NOT_REQUIRED)
        fun reusable(id: PermId, required: Boolean): State {
            if (!required) return State.NOT_REQUIRED
            if (!snapshotCurrent) return State.UNKNOWN
            val item = snapshot.filter { it.id == id }.singleOrNull() ?: return State.UNKNOWN
            if (item.unconfirmed) return State.UNKNOWN
            return if (item.granted) State.REUSABLE else State.EXPLICIT_AUTHORIZATION_REQUIRED
        }
        return View(
            overlay = reusable(PermId.OVERLAY, usesOverlay),
            accessibility = reusable(PermId.ACCESSIBILITY, usesAccessibility),
            vpn = if (plan.needsVpnReview) State.REVIEW_REQUIRED else State.NOT_REQUIRED,
            oemSource = State.REVIEW_REQUIRED,
        )
    }
}
