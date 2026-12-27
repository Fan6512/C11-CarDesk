package com.cardesk.launcher.ui.map

/** Admission only; showing a frame and forwarding a real gesture have their own positive evidence. */
internal object MapRoutePolicy {
    fun mayOffer(sdk: Int, observableWindows: Boolean, embedGranted: Boolean, inputGranted: Boolean) =
        sdk >= 30 && observableWindows && embedGranted && inputGranted
    fun mayReturn(now: Long, deadline: Long, awake: Boolean, unlocked: Boolean, targetOnOriginalScreen: Boolean) =
        now <= deadline && awake && unlocked && targetOnOriginalScreen
}
