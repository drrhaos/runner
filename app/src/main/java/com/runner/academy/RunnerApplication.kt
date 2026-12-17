package com.runner.academy

import android.app.Application
import com.runner.academy.util.AppLanguage
import com.runner.academy.util.OsmMapConfig
import com.runner.academy.util.ThemeUtils

class RunnerApplication : Application() {

    lateinit var container: AppContainer
        private set

    companion object {
        lateinit var instance: RunnerApplication
            private set
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        container = AppContainer(this)

        OsmMapConfig.apply(this)

        val userPreferences = container.userPreferences
        AppLanguage.migrateLegacy(userPreferences)
        ThemeUtils.applyTheme(userPreferences.themeMode)

        // Rows migrated or imported without derived metrics; continues an interrupted pass
        container.metricsBackfill.start()

        // Debug: unsaved GPS diagnostics recordings (workout discarded) are dropped after a week.
        // Release records nothing, so whatever an older version left behind goes on every start.
        Thread {
            if (BuildConfig.DEBUG) {
                container.gpsDiagnosticsStore.cleanupOrphans(System.currentTimeMillis())
            } else {
                container.gpsDiagnosticsStore.purgeAll()
                userPreferences.forgetGpsDiagnostics()
            }
        }.start()
    }
}
