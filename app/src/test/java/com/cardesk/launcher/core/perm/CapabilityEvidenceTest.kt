package com.cardesk.launcher.core.perm

import org.junit.Assert.*
import org.junit.Test

class CapabilityEvidenceTest {
    @Test fun signatureOrUidDoesNotProveOtherPermission() {
        val evidence = SystemCapabilityEvidence.assess(false, true, true, false, false)
        assertFalse(evidence.authorized)
        assertTrue(evidence.platformSigned)
        assertTrue(evidence.systemUid)
        assertEquals(AuthorizationState.DENIED, evidence.authorization)
        assertFalse(evidence.effectConfirmed)
    }

    @Test fun unreliableReadbackRemainsUnconfirmedNotGranted() {
        assertEquals(AuthorizationState.UNCONFIRMED,
            SystemCapabilityEvidence.assess(false, true, false, false, true).authorization)
        assertEquals(AuthorizationState.UNCONFIRMED,
            SystemCapabilityEvidence.assess(null, true, false, false, false).authorization)
        val granted = SystemCapabilityEvidence.assess(true, false, false, false, true)
        assertTrue(granted.authorized)
        assertFalse(granted.effectConfirmed)
    }

    @Test fun actualSystemIdentityNotInferredFromPlatformSignature() {
        assertFalse(SystemCapabilityEvidence.assess(null, true, false, true, false).authorized)
        assertTrue(SystemCapabilityEvidence.assess(null, false, true, true, false).authorized)
    }

    @Test fun contradictoryLegacyPermissionFlagsFailClosedInCatalog() {
        val permission = PermItemStatus(PermId.SECURE_SETTINGS, granted = true, unconfirmed = true)
        assertEquals(AuthorizationState.UNCONFIRMED, permission.authorization)
        assertTrue(PermId.SECURE_SETTINGS in PermCatalog.missingIds(listOf(permission)))
        assertFalse(PermId.SECURE_SETTINGS in PermCatalog.deniedIds(listOf(permission)))
        assertTrue(PermId.SECURE_SETTINGS in PermCatalog.unconfirmedIds(listOf(permission)))
        assertFalse(PermCatalog.shouldPromptStartupDialog(listOf(permission)))
    }
}
