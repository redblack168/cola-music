package com.colamusic.core.network

import com.colamusic.core.network.emby.EmbyApi
import com.colamusic.core.network.emby.EmbyAuthInterceptor
import com.colamusic.core.network.emby.EmbySessionStore
import com.colamusic.core.network.plex.PlexApi
import com.colamusic.core.network.plex.PlexAuthInterceptor
import com.colamusic.core.network.plex.PlexConfig
import com.colamusic.core.network.plex.PlexSessionStore
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import javax.inject.Named
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides @Singleton
    fun json(): Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
        coerceInputValues = true
    }

    private fun debugLogger(debugLevel: HttpLoggingInterceptor.Level): HttpLoggingInterceptor =
        HttpLoggingInterceptor().apply {
            level = if (BuildConfig.DEBUG) debugLevel else HttpLoggingInterceptor.Level.NONE
            redactHeader("Authorization")
            redactHeader("X-Plex-Token")
            redactHeader("X-Emby-Token")
            redactHeader("X-Emby-Authorization")
            redactHeader("X-Bridge-Key")
        }

    @Provides @Singleton
    fun okHttp(store: SessionStore): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor(SubsonicAuthInterceptor { store.configForAuth() })
            .addInterceptor(debugLogger(HttpLoggingInterceptor.Level.BASIC))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /**
     * Clean client for long-lived media streaming (Media3/ExoPlayer) and offline
     * file downloads. Has NO auth-rewriting interceptor and NO overall callTimeout
     * so long FLAC streams and large offline downloads are never aborted at 60s.
     */
    @Provides @Singleton @Named("streaming")
    fun streamingOkHttp(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /**
     * Clean client for third-party APIs (LRCLIB, NetEase, QQ lyrics, GitHub Releases).
     * Never runs Subsonic/Emby/Plex auth interceptors.
     */
    @Provides @Singleton @Named("plain")
    fun plainOkHttp(): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor(debugLogger(HttpLoggingInterceptor.Level.BASIC))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    @Provides @Singleton
    fun retrofit(client: OkHttpClient, json: Json): Retrofit {
        // The base URL is a placeholder; the auth interceptor rewrites scheme/host/port/path.
        return Retrofit.Builder()
            .baseUrl("http://127.0.0.1/")
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
    }

    @Provides @Singleton
    fun subsonicApi(retrofit: Retrofit): SubsonicApi = retrofit.create(SubsonicApi::class.java)

    // ---- Plex: separate OkHttp + Retrofit stack ----

    @Provides @Singleton
    fun plexAuthInterceptor(store: PlexSessionStore): PlexAuthInterceptor =
        PlexAuthInterceptor { store.configForAuth() }

    @Provides @Singleton @Named("plex")
    fun plexOkHttp(plexAuth: PlexAuthInterceptor): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor(plexAuth)
            .addInterceptor(debugLogger(HttpLoggingInterceptor.Level.HEADERS))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    @Provides @Singleton @Named("plex")
    fun plexRetrofit(@Named("plex") client: OkHttpClient, json: Json): Retrofit =
        Retrofit.Builder()
            .baseUrl("http://127.0.0.1/")
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()

    @Provides @Singleton
    fun plexApi(@Named("plex") retrofit: Retrofit): PlexApi =
        retrofit.create(PlexApi::class.java)

    // ---- Emby: separate OkHttp + Retrofit stack ----

    @Provides @Singleton
    fun embyAuthInterceptor(store: EmbySessionStore): EmbyAuthInterceptor =
        EmbyAuthInterceptor(
            configSource = { store.current.value },
            pendingBaseUrl = { store.pendingBaseUrl() },
        )

    @Provides @Singleton @Named("emby")
    fun embyOkHttp(embyAuth: EmbyAuthInterceptor): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor(embyAuth)
            .addInterceptor(debugLogger(HttpLoggingInterceptor.Level.HEADERS))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    @Provides @Singleton @Named("emby")
    fun embyRetrofit(@Named("emby") client: OkHttpClient, json: Json): Retrofit =
        Retrofit.Builder()
            .baseUrl("http://127.0.0.1/")
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()

    @Provides @Singleton
    fun embyApi(@Named("emby") retrofit: Retrofit): EmbyApi =
        retrofit.create(EmbyApi::class.java)
}
