package com.fx3studio.app

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/** Hilt is the composition root; long-lived singletons are created once in [AppContainer] and provided via [di.AppModule]. */
@HiltAndroidApp
class FX3App : Application(), Configuration.Provider {
    lateinit var container: AppContainer
        private set

    @Inject lateinit var workerFactory: HiltWorkerFactory

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.start()
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()
}
