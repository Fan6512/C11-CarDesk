package com.cardesk.launcher.core

internal object MapModeChoice {
    fun normalized(value: String?) = if (value == "embed") "embed" else "float"
}
