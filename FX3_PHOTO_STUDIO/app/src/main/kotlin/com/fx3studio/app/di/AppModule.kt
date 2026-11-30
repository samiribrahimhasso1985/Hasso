package com.fx3studio.app.di

import android.app.Application
import com.fx3studio.app.AppContainer
import com.fx3studio.app.FX3App
import com.fx3studio.data.db.StudioDatabase
import com.fx3studio.domain.repository.CustomerRepository
import com.fx3studio.domain.repository.PhotoRepository
import com.fx3studio.domain.settings.SettingsRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides @Singleton fun container(app: Application): AppContainer = (app as FX3App).container
    @Provides fun database(c: AppContainer): StudioDatabase = c.db
    @Provides fun photos(c: AppContainer): PhotoRepository = c.photos
    @Provides fun customers(c: AppContainer): CustomerRepository = c.customers
    @Provides fun settings(c: AppContainer): SettingsRepository = c.settingsRepository
}
