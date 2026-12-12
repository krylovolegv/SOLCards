package com.lightnotes.app.ui

import android.app.Activity
import android.os.Build
import android.view.Display

object HighRefreshRateHelper {

    fun applyHighRefreshRate(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val display = activity.display ?: return
                val currentMode = display.mode
                val supportedModes = display.supportedModes

                var bestMode: Display.Mode? = null
                var highestRate = currentMode.refreshRate

                for (mode in supportedModes) {
                    if (mode.physicalWidth == currentMode.physicalWidth &&
                        mode.physicalHeight == currentMode.physicalHeight
                    ) {
                        if (mode.refreshRate > highestRate && mode.refreshRate <= 144.1f) {
                            highestRate = mode.refreshRate
                            bestMode = mode
                        }
                    }
                }

                if (bestMode != null) {
                    val params = activity.window.attributes
                    params.preferredDisplayModeId = bestMode.modeId
                    activity.window.attributes = params
                }
            } catch (_: Throwable) {
                // Ignore unsupported vendor display modes
            }
        }
    }
}
