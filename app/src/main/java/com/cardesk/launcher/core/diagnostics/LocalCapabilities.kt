package com.cardesk.launcher.core.diagnostics

import android.content.Context
import android.hardware.camera2.CameraManager
import android.os.Build
import com.cardesk.launcher.core.SystemOps
import com.cardesk.launcher.core.perm.PermId
import com.cardesk.launcher.core.perm.PermissionCenter
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Global read-only diagnostics collection. Called by the explicitly clicked settings action only. */
internal object LocalCapabilities {
    val owner = LocalCapabilityOwner()
    // At most one background read, no queue or repeated hidden probes when a page is reopened.
    private val worker = ThreadPoolExecutor(0,1,15,TimeUnit.SECONDS,SynchronousQueue<Runnable>()) { task ->
        Thread(task,"local-capability-read").apply { isDaemon = true }
    }
    fun execute(task: () -> Unit): Boolean = runCatching { worker.execute { task() }; true }.getOrDefault(false)
    fun read(context: Context): LocalCapabilitySnapshot? {
        val app = context.applicationContext
        fun identity() = SystemOps.systemUidStatus(app) to SystemOps.platformSignatureStatus(app)
        val initial = identity()
        val raw = LocalCapabilitySnapshot.Raw(Build.MODEL,Build.DEVICE,Build.PRODUCT,Build.VERSION.RELEASE,
            Build.VERSION.SDK_INT,Build.ID,Build.SUPPORTED_ABIS?.toList(),initial.first,initial.second,
            PermissionCenter.localCapabilityStatus(app,PermId.SECURE_SETTINGS),
            PermissionCenter.localCapabilityStatus(app,PermId.OVERLAY),
            PermissionCenter.localCapabilityStatus(app,PermId.ACCESSIBILITY),
            // Public framework enumeration only, never open a camera or preserve its identifiers.
            runCatching { (app.getSystemService(Context.CAMERA_SERVICE) as? CameraManager)?.cameraIdList?.size }.getOrNull(), BlindFirmwareReader.observe())
        if (identity() != initial) return null // identity drift during collection: no snapshot
        return LocalCapabilitySnapshot.sanitize(raw)
    }
}
