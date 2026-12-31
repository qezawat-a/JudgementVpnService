package com.judgementray.app.data.local

import androidx.room.*
import com.judgementray.app.core.model.*
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json

/**
 * Room stores each profile once, as indexed columns (for queries/UI) plus a
 * serialized [ServerProfile] payload. This avoids a fragile 1:1 column mirror
 * of every protocol-specific option and lets new URI fields ship without a
 * migration.
 */
@Entity(tableName = "profiles")
data class ProfileEntity(
    @PrimaryKey val id: String,
    val name: String,
    val protocol: String,
    val address: String,
    val port: Int,
    val subscriptionId: String?,
    val latencyMs: Int?,
    val payloadJson: String,
)

@Dao
interface ProfileDao {
    @Query("SELECT * FROM profiles ORDER BY name ASC")
    fun observeAll(): Flow<List<ProfileEntity>>

    @Query("SELECT * FROM profiles WHERE subscriptionId = :subId ORDER BY name ASC")
    fun observeBySubscription(subId: String): Flow<List<ProfileEntity>>

    @Query("SELECT * FROM profiles WHERE id = :id")
    suspend fun byId(id: String): ProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(profiles: List<ProfileEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: ProfileEntity)

    @Query("DELETE FROM profiles WHERE subscriptionId = :subId")
    suspend fun deleteBySubscription(subId: String)

    @Query("DELETE FROM profiles WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("UPDATE profiles SET latencyMs = :ms WHERE id = :id")
    suspend fun setLatency(id: String, ms: Int?)

    @Query("UPDATE profiles SET latencyMs = NULL WHERE id IN (:ids)")
    suspend fun clearLatency(ids: List<String>)

    @Query("SELECT * FROM profiles ORDER BY name ASC")
    suspend fun all(): List<ProfileEntity>

    @Query("DELETE FROM profiles WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)

    /** Atomically swap a subscription's nodes (no empty list flash / half state on failure). */
    @Transaction
    suspend fun replaceSubscription(subId: String, profiles: List<ProfileEntity>) {
        deleteBySubscription(subId)
        upsertAll(profiles)
    }
}

@Entity(tableName = "subscriptions")
data class SubscriptionEntity(
    @PrimaryKey val id: String,
    val name: String,
    val url: String,
    val lastUpdatedEpochMs: Long,
    val payloadJson: String?,
    /** Included in automatic updates (added in schema v2). */
    @ColumnInfo(defaultValue = "1") val enabled: Boolean = true,
)

@Dao
interface SubscriptionDao {
    @Query("SELECT * FROM subscriptions ORDER BY name ASC")
    fun observeAll(): Flow<List<SubscriptionEntity>>

    @Query("SELECT * FROM subscriptions WHERE id = :id")
    suspend fun byId(id: String): SubscriptionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(subscription: SubscriptionEntity)

    @Query("DELETE FROM subscriptions WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT * FROM subscriptions ORDER BY name ASC")
    suspend fun all(): List<SubscriptionEntity>
}

@Database(
    entities = [ProfileEntity::class, SubscriptionEntity::class],
    version = 2,
    // exportSchema=false: no schemaLocation KSP arg configured; flip to true
    // (with room.schemaLocation) once migration tests exist.
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun profileDao(): ProfileDao
    abstract fun subscriptionDao(): SubscriptionDao
}

/** v1 -> v2: subscriptions.enabled (auto-update toggle). Keeps every server. */
val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE subscriptions ADD COLUMN enabled INTEGER NOT NULL DEFAULT 1")
    }
}

private val profileJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

fun ServerProfile.toEntity(): ProfileEntity = ProfileEntity(
    id = id,
    name = name,
    protocol = protocol.name,
    address = address,
    port = port,
    subscriptionId = subscriptionId,
    latencyMs = latencyMs,
    payloadJson = profileJson.encodeToString(ServerProfile.serializer(), this),
)

// latencyMs lives in its own column (updated by tests); the payload copy is stale.
fun ProfileEntity.toProfile(): ServerProfile =
    profileJson.decodeFromString(ServerProfile.serializer(), payloadJson).copy(latencyMs = latencyMs)

fun SubscriptionGroup.toEntity(): SubscriptionEntity = SubscriptionEntity(
    id = id, name = name, url = url,
    lastUpdatedEpochMs = lastUpdatedEpochMs,
    payloadJson = userInfo?.let { profileJson.encodeToString(SubscriptionInfo.serializer(), it) },
    enabled = enabled,
)

fun SubscriptionEntity.toGroup(): SubscriptionGroup = SubscriptionGroup(
    id = id, name = name, url = url, lastUpdatedEpochMs = lastUpdatedEpochMs,
    userInfo = payloadJson?.let { runCatching { profileJson.decodeFromString(SubscriptionInfo.serializer(), it) }.getOrNull() },
    enabled = enabled,
)
