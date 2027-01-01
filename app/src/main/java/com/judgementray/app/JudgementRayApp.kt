package com.judgementray.app

import android.app.Application
import android.os.Build
import com.judgementray.app.vpn.UnderlyingNetwork
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.SetupOptions
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.judgementray.app.work.SubscriptionUpdateWorker
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@HiltAndroidApp
class JudgementRayApp : Application(), Configuration.Provider {

    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var preferences: com.judgementray.app.data.local.AppPreferences
    @Inject lateinit var subscriptionDao: com.judgementray.app.data.local.SubscriptionDao
    @Inject lateinit var profileDao: com.judgementray.app.data.local.ProfileDao
    @Inject lateinit var fetcher: com.judgementray.app.data.remote.SubscriptionFetcher

    private val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
        setupCore()
        appScope.launch { runCatching { preferences.migrateRemoteDnsOnce() } }
        appScope.launch {
            val hours = preferences.subscriptionUpdateHours.first()
            SubscriptionUpdateWorker.schedule(this@JudgementRayApp, hours, replace = false)
        }
        appScope.launch {
            runCatching {
                com.judgementray.app.data.remote.DefaultSubscription.seedOnce(preferences, subscriptionDao, profileDao, fetcher)
            }.onFailure { android.util.Log.e("JudgementRayApp", "default subscription seed failed", it) }
        }
    }

    /** One-time sing-box (libbox) init: working dirs + Go runtime quirks. */
    private fun setupCore() {
        UnderlyingNetwork.init(this)
        val base = filesDir.apply { mkdirs() }
        val working = (getExternalFilesDir(null) ?: java.io.File(filesDir, "core")).apply { mkdirs() }
        val temp = cacheDir.apply { mkdirs() }
        CrashReporter.surfacePrevious(this, java.io.File(working, "stderr.log"))
        runCatching {
            Libbox.setup(SetupOptions().also {
                it.basePath = base.path
                it.workingPath = working.path
                it.tempPath = temp.path
                // https://github.com/golang/go/issues/68760 (Android 7.x and 9+)
                it.fixAndroidStack = Build.VERSION.SDK_INT in Build.VERSION_CODES.N..Build.VERSION_CODES.N_MR1 ||
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
            })
            Libbox.redirectStderr(java.io.File(working, "stderr.log").path)
        }.onFailure { android.util.Log.e("JudgementRayApp", "libbox setup failed", it) }
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()
}
