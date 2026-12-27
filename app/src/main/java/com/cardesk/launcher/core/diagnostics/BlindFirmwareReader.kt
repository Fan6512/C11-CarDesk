package com.cardesk.launcher.core.diagnostics

import android.os.Build
import com.cardesk.launcher.blind.BlindSourcePlan

/** Cheap public Build constants only. Never reads live vehicle/camera state or persists raw identity. */
internal object BlindFirmwareReader {
    fun observe(): BlindSourcePlan.FirmwareObservation = runCatching {
        BlindSourcePlan.observeFirmware(Build.VERSION.SDK_INT, Build.FINGERPRINT,
            Build.VERSION.INCREMENTAL, Build.SUPPORTED_ABIS?.toList())
    }.getOrDefault(BlindSourcePlan.FirmwareObservation.UNKNOWN)
}
