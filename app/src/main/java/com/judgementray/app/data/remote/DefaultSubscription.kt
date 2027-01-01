package com.judgementray.app.data.remote

import com.judgementray.app.core.model.SubscriptionGroup
import com.judgementray.app.data.local.AppPreferences
import com.judgementray.app.data.local.ProfileDao
import com.judgementray.app.data.local.SubscriptionDao
import com.judgementray.app.data.local.toEntity

/**
 * Built-in free subscription that every new install gets once. The list lives
 * in a GitHub Gist (un-pinned raw URL = always the latest revision), so servers
 * are changed by editing the gist, with no app release. Added only once: if the
 * user deletes the group it stays deleted. Refreshed like any subscription.
 */
object DefaultSubscription {
    const val ID = "builtin-free-sub"
    const val NAME = "سرورهای رایگان"
    const val URL =
        "https://gist.githubusercontent.com/qezawat-a/6e968a05d422c5043b7036099769a20d/raw/cloady-x-ray.txt"

    suspend fun seedOnce(
        preferences: AppPreferences,
        subscriptionDao: SubscriptionDao,
        profileDao: ProfileDao,
        fetcher: SubscriptionFetcher,
    ) {
        if (preferences.defaultSubSeeded()) return
        val group = SubscriptionGroup(id = ID, name = NAME, url = URL)
        subscriptionDao.upsert(group.toEntity())
        preferences.setDefaultSubSeeded()
        // First fetch now; on failure the periodic worker / manual refresh fills it later.
        runCatching {
            val fetched = fetcher.fetch(URL, ID)
            if (fetched.profiles.isNotEmpty()) {
                profileDao.replaceSubscription(ID, fetched.profiles.map { it.toEntity() })
                subscriptionDao.upsert(group.copy(lastUpdatedEpochMs = System.currentTimeMillis()).toEntity())
            }
        }.onFailure { android.util.Log.w("DefaultSubscription", "first fetch failed", it) }
    }
}
