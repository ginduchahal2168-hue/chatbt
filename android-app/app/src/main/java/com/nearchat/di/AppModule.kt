package com.nearchat.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Room
import com.nearchat.data.crypto.AndroidKeystoreIdentityStorage
import com.nearchat.data.crypto.IdentityKeyStorage
import com.nearchat.data.db.MIGRATION_1_2
import com.nearchat.data.db.MIGRATION_2_3
import com.nearchat.data.db.MIGRATION_3_4
import com.nearchat.data.db.MIGRATION_4_5
import com.nearchat.data.db.MIGRATION_5_6
import com.nearchat.data.db.NearChatDao
import com.nearchat.data.db.NearChatDatabase
import com.nearchat.data.nearby.NearbyTransportManager
import com.nearchat.data.transport.TransportManager
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

private val Context.nearChatDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "nearchat_preferences"
)

@Module
@InstallIn(SingletonComponent::class)
abstract class BindingsModule {
    @Binds
    @Singleton
    abstract fun bindTransportManager(impl: NearbyTransportManager): TransportManager

    @Binds
    @Singleton
    abstract fun bindIdentityKeyStorage(impl: AndroidKeystoreIdentityStorage): IdentityKeyStorage
}

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): NearChatDatabase =
        Room.databaseBuilder(
            context,
            NearChatDatabase::class.java,
            "nearchat_offline.db"
        )
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
            .build()

    @Provides
    @Singleton
    fun provideDao(db: NearChatDatabase): NearChatDao = db.dao()

    @Provides
    @Singleton
    fun provideDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        context.nearChatDataStore
}
