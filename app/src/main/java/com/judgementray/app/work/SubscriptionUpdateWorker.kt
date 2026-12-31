package com.judgementray.app.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.*
import com.judgementray.app.data.local.SubscriptionDao
import com.judgementray.app.data.local.ProfileDao
import com.judgementray.app.data.local.toEntity
import com.judgementray.app.data.remote.SubscriptionFetcher
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/**
 * Periodic subscription refresh. Enqueued by JudgementRayApp on first run;
 * [REPLACE] policy keeps exactly one schedule. Requires network.
 */
@HiltWorker
class SubscriptionUpdateWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val fetcher: SubscriptionFetcher,
    private val subscriptionDao: SubscriptionDao,
    private val profileDao: ProfileDao,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val subs = subscriptionDao.observeAllOnce()
        if (subs.isEmpty()) return Result.success()
        var allOk = true
        for (sub in subs) {
            if (sub.url.isBlank()) continue
            runCatching {
                val fetched = fetcher.fetch(sub.url, sub.id)
                check(fetched.profiles.isNotEmpty()) { "Empty subscription" }
                profileDao.deleteBySubscription(sub.id)
                profileDao.upsertAll(fetched.profiles.map { it.toEntity() })
                subscriptionDao.upsert(
                    sub.copy(
                        lastUpdatedEpochMs = System.currentTimeMillis(),
                        payloadJson = fetched.userInfo?.let {
                            kotlinx.serialization.json.Json.encodeToString(
                                com.judgementray.app.core.model.SubscriptionInfo.serializer(), it
                            )
                        },
                    )
                )
            }.onFailure { allOk = false }
        }
        return if (allOk) Result.success() else Result.retry()
    }

    companion object {
        private const val UNIQUE_NAME = "subscription-auto-update"

        fun enqueue(context: Context, intervalHours: Long = 12) {
            val request = PeriodicWorkRequestBuilder<SubscriptionUpdateWorker>(intervalHours, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_NAME, ExistingPeriodicWorkPolicy.KEEP, request
            )
        }
    }
}

// Room DAOs expose Flow; the worker needs a one-shot snapshot without collecting forever.
private suspend fun SubscriptionDao.observeAllOnce() = observeAll().first()
