package com.cardesk.launcher.core.update

import android.content.Context
import com.cardesk.launcher.core.SystemOps
import com.cardesk.launcher.core.apkstore.ApkStore
import com.cardesk.launcher.core.apkstore.ApkEntry
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ArtifactPolicyTest {
    @Test fun thirdPartyAndUnverifiedSelfUpdateAreClosed() {
        assertFalse(ArtifactPolicy.THIRD_PARTY_APK_ENABLED)
        assertFalse(ArtifactPolicy.TRUSTED_SELF_UPDATE_ENABLED)
        assertFalse(ArtifactPolicy.allowsInstall(false))
        assertFalse(ArtifactPolicy.allowsInstall(true))
        val context: Context = RuntimeEnvironment.getApplication()
        val file = File(context.cacheDir, "untrusted.apk")
        assertTrue(ApkStore.fetchIndex(context) is ApkStore.FetchResult.Failed)
        assertNull(ApkStore.download(context, ApkEntry("", file.name, "https://example.invalid/a.apk", 0, "", "")))
        assertTrue(ApkStore.install(context, file) is AppUpdate.InstallResult.Fail)
        assertTrue(AppUpdate.installExternal(context, file) is AppUpdate.InstallResult.Fail)
        assertTrue(AppUpdate.install(context, file) is AppUpdate.InstallResult.Fail)
        assertTrue(AppUpdate.check(context) is AppUpdate.CheckResult.Failed)
        assertFalse(SystemOps.installApk(context, file))
        assertFalse(SystemOps.downloadAndInstall(context, "https://example.invalid/a.apk"))
    }
}
