package com.judgementray.app.di

import android.content.Context
import androidx.room.Room
import com.judgementray.app.core.converter.ClashYamlGenerator
import com.judgementray.app.core.converter.ConfigGenerator
import com.judgementray.app.core.converter.SingBoxGenerator
import com.judgementray.app.core.converter.XrayJsonGenerator
import com.judgementray.app.data.local.AppDatabase
import com.judgementray.app.data.local.ProfileDao
import com.judgementray.app.data.local.SubscriptionDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, "judgement_ray.db")
            .addMigrations(com.judgementray.app.data.local.MIGRATION_1_2)
            .build()

    @Provides
    fun provideProfileDao(db: AppDatabase): ProfileDao = db.profileDao()

    @Provides
    fun provideSubscriptionDao(db: AppDatabase): SubscriptionDao = db.subscriptionDao()

    /** Default engine config (the one handed to JudgementVpnService). */
    @Provides
    @Singleton
    fun provideEngineGenerator(): ConfigGenerator = SingBoxGenerator

    @Provides
    fun provideAllGenerators(): Map<String, ConfigGenerator> = mapOf(
        "clash" to ClashYamlGenerator,
        "singbox" to SingBoxGenerator,
        "xray" to XrayJsonGenerator,
    )
}
