# Keep API & lyrics serialization model classes (kotlinx.serialization)
-keep class com.colamusic.core.network.dto.** { *; }
-keep class com.colamusic.core.network.emby.** { *; }
-keep class com.colamusic.core.network.plex.** { *; }
-keep class com.colamusic.core.network.bridge.** { *; }
-keep class com.colamusic.core.lyrics.provider.** { *; }
-keep class com.colamusic.core.model.** { *; }

# Keep WorkManager workers (DownloadSongWorker is resolved reflectively by DownloadScheduler)
-keep class com.colamusic.sync.** { *; }

# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keep,includedescriptorclasses class com.colamusic.**$$serializer { *; }
-keepclassmembers class com.colamusic.** {
    *** Companion;
}
-keepclasseswithmembers class com.colamusic.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Room
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-dontwarn androidx.room.paging.**

# Media3
-keep class androidx.media3.** { *; }

# OkHttp
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Hilt
-keep,allowobfuscation,allowshrinking @dagger.hilt.android.lifecycle.HiltViewModel class *
