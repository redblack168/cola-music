package com.colamusic.ui

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.themeDataStore by preferencesDataStore(name = "cola_theme")

@Singleton
class ThemePreferences @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val KEY_PALETTE = stringPreferencesKey("palette")
    private val KEY_APPEARANCE = stringPreferencesKey("appearance_mode")

    val palette: Flow<ColaPalette> = context.themeDataStore.data.map { prefs ->
        prefs[KEY_PALETTE]?.let { name ->
            runCatching { ColaPalette.valueOf(name) }.getOrDefault(ColaPalette.ColaRed)
        } ?: ColaPalette.ColaRed
    }

    val appearanceMode: Flow<AppearanceMode> = context.themeDataStore.data.map { prefs ->
        prefs[KEY_APPEARANCE]?.let { name ->
            runCatching { AppearanceMode.valueOf(name) }.getOrDefault(AppearanceMode.System)
        } ?: AppearanceMode.System
    }

    suspend fun setPalette(p: ColaPalette) {
        context.themeDataStore.edit { it[KEY_PALETTE] = p.name }
    }

    suspend fun setAppearanceMode(mode: AppearanceMode) {
        context.themeDataStore.edit { it[KEY_APPEARANCE] = mode.name }
    }
}

@Module
@InstallIn(SingletonComponent::class)
object ThemePreferencesModule
