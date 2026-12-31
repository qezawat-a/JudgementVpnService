package com.judgementray.app.data.local

import com.judgementray.app.core.model.EngineSettings
import com.judgementray.app.core.model.ServerProfile
import com.judgementray.app.core.model.SubscriptionGroup
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class BackupFile(
    val format: String = "judgement-ray-backup",
    val version: Int = 1,
    val createdEpochMs: Long = System.currentTimeMillis(),
    val profiles: List<ServerProfile> = emptyList(),
    val subscriptions: List<SubscriptionGroup> = emptyList(),
    val engine: EngineSettings? = null,
    val selectedProfileId: String? = null,
    val smartMode: Boolean = true,
)

/** Export / import of every server, group and setting as one JSON document. */
@Singleton
class BackupManager @Inject constructor(
    private val profileDao: ProfileDao,
    private val subscriptionDao: SubscriptionDao,
    private val preferences: AppPreferences,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    suspend fun export(): String = json.encodeToString(
        BackupFile.serializer(),
        BackupFile(
            profiles = profileDao.all().map { it.toProfile() },
            subscriptions = subscriptionDao.all().map { it.toGroup() },
            engine = preferences.engine(),
            selectedProfileId = preferences.selectedProfileId.first(),
            smartMode = preferences.smartMode.first(),
        ),
    )

    /** Merges a backup into the current data (same ids are replaced). Returns (servers, groups). */
    suspend fun import(text: String, restoreSettings: Boolean = true): Pair<Int, Int> {
        val backup = json.decodeFromString(BackupFile.serializer(), text)
        require(backup.format == "judgement-ray-backup") { "Not a Judgement Ray backup file" }
        backup.subscriptions.forEach { subscriptionDao.upsert(it.toEntity()) }
        profileDao.upsertAll(backup.profiles.map { it.toEntity() })
        if (restoreSettings) {
            backup.engine?.let { preferences.setEngine(it) }
            preferences.setSmartMode(backup.smartMode)
            backup.selectedProfileId?.let { preferences.setSelectedProfileId(it) }
        }
        return backup.profiles.size to backup.subscriptions.size
    }
}
