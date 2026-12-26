package com.cardesk.launcher.core.perm

/** System/permission facts never attest that a subsequent operation worked. */
enum class AuthorizationState { CONFIRMED, DENIED, UNCONFIRMED }

data class SystemCapabilityEvidence(
    val authorization: AuthorizationState,
    val platformSigned: Boolean,
    val systemUid: Boolean,
) {
    val authorized: Boolean get() = authorization == AuthorizationState.CONFIRMED
    // A read-only capability report cannot confirm a write's eventual effect.
    val effectConfirmed: Boolean get() = false

    companion object {
        internal fun assess(permissionGranted: Boolean?, platformSigned: Boolean, systemUid: Boolean,
                            uidCapability: Boolean, unreliableReadback: Boolean): SystemCapabilityEvidence {
            val state = when {
                uidCapability && systemUid -> AuthorizationState.CONFIRMED
                uidCapability -> AuthorizationState.DENIED
                permissionGranted == true -> AuthorizationState.CONFIRMED
                permissionGranted == null || unreliableReadback -> AuthorizationState.UNCONFIRMED
                else -> AuthorizationState.DENIED
            }
            return SystemCapabilityEvidence(state, platformSigned, systemUid)
        }
    }
}
