package com.cardesk.launcher.core

/**
 * OEM broadcasts carry gestures only. Never use an extra as an action, app
 * package, task id, or vehicle-control argument. Resolve bindings locally.
 */
internal object BroadcastActions {
    fun permits(action: KeyActionResolver.Action, task: ScheduledTask? = null): Boolean {
        if (action.isNone || action.isIncomplete) return false
        return when (action.action) {
            Prefs.ACTION_VOICE_ASSIST, Prefs.ACTION_OPEN_APP -> true
            Prefs.ACTION_360_TOGGLE -> true
            Prefs.ACTION_AUTOMATION -> task != null && task.id == action.target && permitsTask(task)
            else -> false
        }
    }

    fun permitsTask(task: ScheduledTask): Boolean =
        task.target.isNotBlank() && ScheduledTasks.isAutomaticActionAllowed(task.action) &&
            (task.action == ScheduledTasks.ACTION_APP || task.action == ScheduledTasks.ACTION_TTS)

    fun taskFor(action: KeyActionResolver.Action, prefs: Prefs): ScheduledTask? =
        if (action.action == Prefs.ACTION_AUTOMATION && !action.isIncomplete)
            ScheduledTasks.load(prefs).firstOrNull { it.id == action.target }
        else null

    fun allowed(action: KeyActionResolver.Action, prefs: Prefs): Boolean =
        permits(action, taskFor(action, prefs))
}
