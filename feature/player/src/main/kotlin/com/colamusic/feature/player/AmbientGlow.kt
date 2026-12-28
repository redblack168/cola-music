package com.colamusic.feature.player

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.palette.graphics.Palette
import coil.compose.AsyncImagePainter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Extracts dominant and vibrant colors from album artwork off the main thread
 * so Now Playing gradients, halos, and accents adapt smoothly to each track.
 */
@Composable
fun rememberAmbientColors(key: Any?): MutableState<AmbientColors> =
    remember(key) { mutableStateOf(AmbientColors.Default) }

data class AmbientColors(
    val dominant: Color,
    val vibrant: Color,
) {
    companion object {
        val Default = AmbientColors(Color.Unspecified, Color.Unspecified)
    }
}

/**
 * Safely scales and runs Palette extraction on [Dispatchers.Default].
 * Copies hardware bitmaps to software if needed so Palette never crashes.
 */
fun extractAmbientColorsAsync(
    scope: CoroutineScope,
    state: AsyncImagePainter.State,
    out: MutableState<AmbientColors>,
) {
    if (state !is AsyncImagePainter.State.Success) return
    val rawBitmap: Bitmap = (state.result.drawable as? BitmapDrawable)?.bitmap ?: return
    scope.launch(Dispatchers.Default) {
        val extracted = runCatching {
            val software = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
                rawBitmap.config == Bitmap.Config.HARDWARE
            ) {
                rawBitmap.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                rawBitmap
            }
            val scaled = if (software.width > 144 || software.height > 144) {
                Bitmap.createScaledBitmap(software, 144, 144, false).also {
                    if (software !== rawBitmap) software.recycle()
                }
            } else {
                software
            }
            try {
                val palette = Palette.from(scaled).clearFilters().generate()
                val domInt = palette.getDarkVibrantColor(
                    palette.getDarkMutedColor(
                        palette.getDominantColor(0)
                    )
                )
                val vibInt = palette.getVibrantColor(
                    palette.getLightVibrantColor(
                        palette.getMutedColor(0)
                    )
                )
                AmbientColors(
                    dominant = if (domInt != 0) Color(domInt) else Color.Unspecified,
                    vibrant = if (vibInt != 0) Color(vibInt) else Color.Unspecified,
                )
            } finally {
                if (scaled !== rawBitmap && !scaled.isRecycled) scaled.recycle()
            }
        }.getOrNull() ?: return@launch

        withContext(Dispatchers.Main) {
            out.value = extracted
        }
    }
}
