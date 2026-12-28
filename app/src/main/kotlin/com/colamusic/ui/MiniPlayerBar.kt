package com.colamusic.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.colamusic.core.model.Song
import com.colamusic.core.player.PlayerController
import com.colamusic.core.player.StreamPolicy
import com.colamusic.core.ui.ColaFormatters
import com.colamusic.core.ui.CoverArt
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/**
 * Floating elevated MiniPlayer card pinned above bottom navigation (or bottom
 * edge on detail screens). Features a subtle 2dp progress hairline along its
 * bottom edge, album cover fallback, and crisp ellipsis truncation.
 */
@Composable
fun MiniPlayerBar(
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
    vm: MiniPlayerViewModel = hiltViewModel(),
) {
    val song by vm.currentSong.collectAsStateWithLifecycle()
    val playing by vm.isPlaying.collectAsStateWithLifecycle()
    val s = song
    AnimatedVisibility(
        visible = s != null,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
        modifier = modifier,
    ) {
        if (s != null) {
            MiniPlayerContent(
                song = s,
                isPlaying = playing,
                policy = vm.policy,
                positionFlow = vm.positionMs,
                durationFlow = vm.durationMs,
                onTap = onTap,
                onToggle = vm::toggle,
                onNext = vm::next,
            )
        }
    }
}

@Composable
private fun MiniPlayerContent(
    song: Song,
    isPlaying: Boolean,
    policy: StreamPolicy,
    positionFlow: StateFlow<Long>,
    durationFlow: StateFlow<Long>,
    onTap: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
) {
    val coverUrl = remember(song.coverArt) { policy.coverArtUrl(song.coverArt, 160) }
    val shape = RoundedCornerShape(14.dp)

    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 4.dp,
        shadowElevation = 6.dp,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .clip(shape)
            .clickable(onClick = onTap),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CoverArt(
                    url = coverUrl,
                    contentDescription = song.title,
                    shape = RoundedCornerShape(8.dp),
                    iconSize = 20.dp,
                    modifier = Modifier.size(44.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = song.title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = ColaFormatters.joinMeta(song.artist, song.album)
                    if (subtitle.isNotEmpty()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(onClick = onToggle) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (isPlaying) "暂停" else "播放",
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                IconButton(onClick = onNext) {
                    Icon(
                        imageVector = Icons.Default.SkipNext,
                        contentDescription = "下一首",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            MiniProgressBar(positionFlow = positionFlow, durationFlow = durationFlow)
        }
    }
}

@Composable
private fun MiniProgressBar(
    positionFlow: StateFlow<Long>,
    durationFlow: StateFlow<Long>,
) {
    val pos by positionFlow.collectAsStateWithLifecycle()
    val dur by durationFlow.collectAsStateWithLifecycle()
    val fraction = if (dur > 0L) (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f) else 0f

    Box(
        Modifier
            .fillMaxWidth()
            .height(2.5.dp)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)),
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction)
                .height(2.5.dp)
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}

@HiltViewModel
class MiniPlayerViewModel @Inject constructor(
    private val controller: PlayerController,
    val policy: StreamPolicy,
) : ViewModel() {
    val currentSong: StateFlow<Song?> = controller.currentSong
    val isPlaying: StateFlow<Boolean> = controller.isPlaying
    val positionMs: StateFlow<Long> = controller.positionMs
    val durationMs: StateFlow<Long> = controller.durationMs
    fun toggle() = controller.toggle()
    fun next() = controller.next()
}
