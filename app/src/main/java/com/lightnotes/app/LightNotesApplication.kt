package com.lightnotes.app

import android.app.Application
import com.lightnotes.app.data.PreferencesRepository
import com.lightnotes.app.ui.UiFormatUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LightNotesApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        appScope.launch {
            val mode = withContext(Dispatchers.IO) {
                PreferencesRepository.getInstance(this@LightNotesApplication).themeModeFlow.first()
            }
            UiFormatUtils.applyThemeMode(mode)
        }
    }
}
