package com.colamusic.feature.player

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.colamusic.core.lyrics.LyricsCandidateView
import com.colamusic.core.model.Lyrics
import com.colamusic.core.model.PlaybackQualityState
import com.colamusic.core.model.QualityPolicy
import com.colamusic.core.model.Song
import com.colamusic.core.model.StreamKind
import com.colamusic.core.ui.ColaFormatters
import com.colamusic.core.ui.CoverArt
import com.colamusic.core.ui.LocalWidthSizeClass
import com.colamusic.core.ui.isExpanded
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NowPlayingScreen(
    onBack: () -> Unit,
    onOpenAlbum: (String) -> Unit = {},
    vm: NowPlayingViewModel = hiltViewModel(),
) {
    val song by vm.song.collectAsStateWithLifecycle()
    val kind by vm.streamKind.collectAsStateWithLifecycle()
    val quality by vm.playbackQuality.collectAsStateWithLifecycle()
    val isPlaying by vm.isPlaying.collectAsStateWithLifecycle()
    val lyrics by vm.lyrics.collectAsStateWithLifecycle()
    val starred by vm.starred.collectAsStateWithLifecycle()
    val shuffle by vm.shuffleOn.collectAsStateWithLifecycle()
    val repeat by vm.repeatMode.collectAsStateWithLifecycle()
    val queue by vm.queue.collectAsStateWithLifecycle()
    val sleepDeadline by vm.sleepDeadline.collectAsStateWithLifecycle()
    val picker by vm.picker.collectAsStateWithLifecycle()
    val playlistsSheet by vm.playlistsSheet.collectAsStateWithLifecycle()

    var queueOpen by remember { mutableStateOf(false) }
    var sleepOpen by remember { mutableStateOf(false) }
    var qualityDialogOpen by remember { mutableStateOf(false) }

    val coverUrl = remember(song?.coverArt) { vm.coverUrl() }
    val ambientState = rememberAmbientColors(key = coverUrl)
    val coScope = rememberCoroutineScope()
    val isExpandedLayout = LocalWidthSizeClass.current.isExpanded

    // Hoisted album-tinted ambient colors smoothly animate across track transitions.
    val targetDominant = ambientState.value.dominant.takeOrElse { MaterialTheme.colorScheme.primaryContainer }
    val targetVibrant = ambientState.value.vibrant.takeOrElse { MaterialTheme.colorScheme.primary }
    val animatedDominant by animateColorAsState(targetDominant, tween(700), label = "np-dom")
    val animatedVibrant by animateColorAsState(targetVibrant, tween(700), label = "np-vib")

    if (queueOpen) {
        QueueSheet(
            queue = queue,
            currentSongId = song?.id,
            coverUrlFor = { vm.coverUrlFor(it, 128) },
            onDismiss = { queueOpen = false },
            onRemove = { vm.removeFromQueue(it) },
            onJump = { vm.jumpTo(it); queueOpen = false },
        )
    }
    if (sleepOpen) {
        SleepTimerSheet(
            deadline = sleepDeadline,
            onDismiss = { sleepOpen = false },
            onPick = { vm.setSleepMinutes(it); sleepOpen = false },
            onEndOfSong = { vm.sleepAtEndOfSong(); sleepOpen = false },
            onCancel = { vm.setSleepMinutes(null); sleepOpen = false },
        )
    }
    if (playlistsSheet.visible) {
        AddToPlaylistSheet(
            state = playlistsSheet,
            onDismiss = { vm.dismissAddToPlaylistSheet() },
            onPick = { vm.addCurrentSongTo(it) },
            onCreate = { vm.createPlaylistWithCurrentSong(it) },
        )
    }
    if (picker.visible) {
        LyricsPickerSheet(
            state = picker,
            onDismiss = vm::dismissLyricsPicker,
            onPick = vm::chooseCandidate,
            onSearch = vm::searchWithOverride,
        )
    }
    if (qualityDialogOpen) {
        StreamQualityDialog(
            song = song,
            kind = kind,
            quality = quality,
            onDismiss = { qualityDialogOpen = false },
        )
    }

    val bg = MaterialTheme.colorScheme.background
    val bgBrush = Brush.verticalGradient(
        colorStops = arrayOf(
            0.0f to animatedDominant.copy(alpha = 0.42f),
            0.38f to bg.copy(alpha = 0.84f),
            1.0f to bg.copy(alpha = 0.98f),
        ),
    )

    Box(
        Modifier
            .fillMaxSize()
            .background(bg),
    ) {
        // Soft ambient cat texture beneath a translucent tinted gradient so it
        // adds gentle depth without ever muddying text contrast.
        Image(
            painter = painterResource(R.drawable.cola_cat_backdrop),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alpha = 0.09f,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            Modifier
                .fillMaxSize()
                .background(bgBrush),
        )

        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 6.dp),
        ) {
            // Top bar
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.Default.KeyboardArrowDown,
                        contentDescription = "收起播放页",
                        modifier = Modifier.size(30.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    stringResource(R.string.now_playing_title).uppercase(),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    letterSpacing = 1.6.sp,
                )
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { vm.toggleStar() }, enabled = song != null) {
                    Icon(
                        imageVector = if (starred) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        contentDescription = if (starred) "取消收藏" else "收藏",
                        tint = if (starred) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                QualityPill(
                    kind = kind,
                    quality = quality,
                    song = song,
                    onClick = { qualityDialogOpen = true },
                )
            }

            if (isExpandedLayout) {
                // Two-pane layout for unfolded foldables & tablets: Cover + Controls left, Synced Lyrics right.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(top = 8.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(28.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CoverPanel(
                            coverUrl = coverUrl,
                            title = song?.title,
                            isPlaying = isPlaying,
                            ambientVibrant = animatedVibrant,
                            ambientDominant = animatedDominant,
                            ambientOut = ambientState,
                            onTap = {},
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        )
                        TrackTitleBlock(
                            song = song,
                            onOpenAlbum = onOpenAlbum,
                        )
                        Spacer(Modifier.height(12.dp))
                        SeekBarSection(
                            positionFlow = vm.position,
                            durationFlow = vm.duration,
                            accentColor = animatedVibrant,
                            onSeek = vm::seekTo,
                        )
                        SecondaryActionRow(
                            shuffle = shuffle,
                            repeat = repeat,
                            hasSong = song != null,
                            sleepActive = sleepDeadline != null,
                            onShuffle = vm::toggleShuffle,
                            onRepeat = vm::cycleRepeat,
                            onQueue = { queueOpen = true },
                            onAddToPlaylist = vm::openAddToPlaylistSheet,
                            onSleep = { sleepOpen = true },
                        )
                        TransportControlsRow(
                            isPlaying = isPlaying,
                            compact = false,
                            onPrev = vm::previous,
                            onToggle = vm::toggle,
                            onNext = vm::next,
                        )
                    }

                    LyricsPanel(
                        lyrics = lyrics,
                        positionFlow = vm.position,
                        coverUrl = coverUrl,
                        ambientDominant = animatedDominant,
                        onSeek = vm::seekTo,
                        onTap = {},
                        onPick = vm::openLyricsPicker,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(24.dp)),
                    )
                }
            } else {
                // Compact phone layout: HorizontalPager (Cover ↔ Lyrics) + adaptive bottom controls.
                val pagerState = rememberPagerState(initialPage = 0, pageCount = { 2 })
                val onLyrics = pagerState.currentPage == 1

                Spacer(Modifier.height(6.dp))
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) { page ->
                    when (page) {
                        0 -> CoverPanel(
                            coverUrl = coverUrl,
                            title = song?.title,
                            isPlaying = isPlaying,
                            ambientVibrant = animatedVibrant,
                            ambientDominant = animatedDominant,
                            ambientOut = ambientState,
                            onTap = { coScope.launch { pagerState.animateScrollToPage(1) } },
                            modifier = Modifier.fillMaxSize(),
                        )
                        1 -> LyricsPanel(
                            lyrics = lyrics,
                            positionFlow = vm.position,
                            coverUrl = coverUrl,
                            ambientDominant = animatedDominant,
                            onSeek = vm::seekTo,
                            onTap = { coScope.launch { pagerState.animateScrollToPage(0) } },
                            onPick = vm::openLyricsPicker,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(20.dp)),
                        )
                    }
                }

                // Animated pill page indicator
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    repeat(2) { i ->
                        val active = pagerState.currentPage == i
                        val pillW by animateDpAsState(if (active) 22.dp else 6.dp, tween(240), label = "pill-w")
                        val pillColor by animateColorAsState(
                            if (active) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                            tween(240),
                            label = "pill-c",
                        )
                        Box(
                            Modifier
                                .padding(horizontal = 4.dp)
                                .size(width = pillW, height = 6.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(pillColor),
                        )
                    }
                }

                AnimatedVisibility(visible = !onLyrics) {
                    TrackTitleBlock(
                        song = song,
                        onOpenAlbum = onOpenAlbum,
                    )
                }

                Spacer(Modifier.height(if (onLyrics) 6.dp else 14.dp))
                SeekBarSection(
                    positionFlow = vm.position,
                    durationFlow = vm.duration,
                    accentColor = animatedVibrant,
                    onSeek = vm::seekTo,
                )

                Spacer(Modifier.height(if (onLyrics) 2.dp else 6.dp))
                SecondaryActionRow(
                    shuffle = shuffle,
                    repeat = repeat,
                    hasSong = song != null,
                    sleepActive = sleepDeadline != null,
                    onShuffle = vm::toggleShuffle,
                    onRepeat = vm::cycleRepeat,
                    onQueue = { queueOpen = true },
                    onAddToPlaylist = vm::openAddToPlaylistSheet,
                    onSleep = { sleepOpen = true },
                )

                Spacer(Modifier.height(if (onLyrics) 4.dp else 10.dp))
                TransportControlsRow(
                    isPlaying = isPlaying,
                    compact = onLyrics,
                    onPrev = vm::previous,
                    onToggle = vm::toggle,
                    onNext = vm::next,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrackTitleBlock(
    song: Song?,
    onOpenAlbum: (String) -> Unit,
) {
    val albumId = song?.albumId
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .let {
                if (albumId != null) {
                    it.clip(RoundedCornerShape(10.dp))
                        .clickable { onOpenAlbum(albumId) }
                        .padding(vertical = 4.dp)
                } else it
            },
    ) {
        Spacer(Modifier.height(10.dp))
        Text(
            text = song?.title ?: "未播放",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .basicMarquee(iterations = Int.MAX_VALUE),
        )
        Spacer(Modifier.height(4.dp))
        val subtitle = ColaFormatters.joinMeta(song?.artist, song?.album)
        if (subtitle.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (albumId != null) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Default.Album,
                        contentDescription = "查看专辑",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

/**
 * Isolated seekbar composable: collects 4Hz [positionFlow] locally so dragging
 * never snaps back and the rest of NowPlayingScreen doesn't recompose on ticks.
 */
@Composable
private fun SeekBarSection(
    positionFlow: StateFlow<Long>,
    durationFlow: StateFlow<Long>,
    accentColor: Color,
    onSeek: (Long) -> Unit,
) {
    val pos by positionFlow.collectAsStateWithLifecycle()
    val dur by durationFlow.collectAsStateWithLifecycle()
    val safeDur = dur.coerceAtLeast(1L).toFloat()

    var isDragging by remember { mutableStateOf(false) }
    var dragPos by remember { mutableFloatStateOf(0f) }

    val shownMs = if (isDragging) dragPos.toLong() else pos.coerceIn(0L, dur.coerceAtLeast(0L))
    val sliderVal = (if (isDragging) dragPos else pos.toFloat()).coerceIn(0f, safeDur)

    Column(Modifier.fillMaxWidth()) {
        Slider(
            value = sliderVal,
            valueRange = 0f..safeDur,
            onValueChange = { v ->
                isDragging = true
                dragPos = v
            },
            onValueChangeFinished = {
                val target = dragPos.toLong()
                isDragging = false
                onSeek(target)
            },
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = accentColor.copy(alpha = 0.22f),
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                ColaFormatters.formatMillis(shownMs),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                ColaFormatters.formatMillis(dur),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SecondaryActionRow(
    shuffle: Boolean,
    repeat: Int,
    hasSong: Boolean,
    sleepActive: Boolean,
    onShuffle: () -> Unit,
    onRepeat: () -> Unit,
    onQueue: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onSleep: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onShuffle) {
            Icon(
                Icons.Default.Shuffle,
                contentDescription = if (shuffle) "关闭随机播放" else "开启随机播放",
                tint = if (shuffle) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onRepeat) {
            Icon(
                imageVector = if (repeat == 2) Icons.Default.RepeatOne else Icons.Default.Repeat,
                contentDescription = when (repeat) {
                    1 -> "列表循环"
                    2 -> "单曲循环"
                    else -> "顺序播放"
                },
                tint = if (repeat != 0) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onQueue) {
            Icon(
                Icons.AutoMirrored.Filled.QueueMusic,
                contentDescription = "播放队列",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onAddToPlaylist, enabled = hasSong) {
            Icon(
                Icons.AutoMirrored.Filled.PlaylistAdd,
                contentDescription = "加入歌单",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onSleep) {
            Icon(
                Icons.Default.Timer,
                contentDescription = "睡眠定时",
                tint = if (sleepActive) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TransportControlsRow(
    isPlaying: Boolean,
    compact: Boolean,
    onPrev: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
) {
    val playSize by animateDpAsState(if (compact) 58.dp else 72.dp, tween(220), label = "play-sz")
    val playIconSize = if (compact) 30.dp else 40.dp
    val sideBtnSize = if (compact) 46.dp else 54.dp
    val sideIconSize = if (compact) 28.dp else 36.dp

    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = if (compact) 6.dp else 14.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onPrev, modifier = Modifier.size(sideBtnSize)) {
            Icon(
                Icons.Default.SkipPrevious,
                contentDescription = "上一首",
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(sideIconSize),
            )
        }
        Surface(
            onClick = onToggle,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shadowElevation = if (compact) 6.dp else 10.dp,
            modifier = Modifier.size(playSize),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (isPlaying) "暂停" else "播放",
                    modifier = Modifier.size(playIconSize),
                )
            }
        }
        IconButton(onClick = onNext, modifier = Modifier.size(sideBtnSize)) {
            Icon(
                Icons.Default.SkipNext,
                contentDescription = "下一首",
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(sideIconSize),
            )
        }
    }
}

@Composable
private fun CoverPanel(
    coverUrl: String?,
    title: String?,
    isPlaying: Boolean,
    ambientVibrant: Color,
    ambientDominant: Color,
    ambientOut: MutableState<AmbientColors>,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val coScope = rememberCoroutineScope()
    val ctx = LocalContext.current

    // Smooth, zero-recomposition breathing scale driven strictly inside graphicsLayer.
    val breathScaleState = remember { mutableFloatStateOf(1f) }
    LaunchedEffect(isPlaying) {
        if (!isPlaying) {
            breathScaleState.floatValue = 1f
            return@LaunchedEffect
        }
        var elapsed = 0f
        var lastNanos = 0L
        while (true) {
            withFrameNanos { now ->
                if (lastNanos != 0L) {
                    val dt = ((now - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    elapsed += dt
                    val wave = (sin(elapsed * PI / 2.8) * 0.5 + 0.5).toFloat()
                    breathScaleState.floatValue = 1f + wave * 0.024f
                }
                lastNanos = now
            }
        }
    }
    val settleScale = animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0.96f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 320f),
        label = "cover-settle",
    )

    Column(
        modifier = modifier.clickable(onClick = onTap),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            val artBoxSize = minOf(maxWidth, maxHeight)
            Box(
                modifier = Modifier.size(artBoxSize),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                ambientVibrant.copy(alpha = if (isPlaying) 0.42f else 0.22f),
                                ambientDominant.copy(alpha = 0.14f),
                                Color.Transparent,
                            ),
                            center = center,
                            radius = size.minDimension * 0.65f,
                        ),
                        radius = size.minDimension * 0.65f,
                        center = center,
                    )
                }
                Box(
                    Modifier
                        .size(artBoxSize * 0.88f)
                        .graphicsLayer {
                            val s = settleScale.value * breathScaleState.floatValue
                            scaleX = s
                            scaleY = s
                            shadowElevation = if (isPlaying) 28f else 14f
                            shape = RoundedCornerShape(22.dp)
                            clip = true
                        }
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    if (coverUrl != null) {
                        AsyncImage(
                            model = ImageRequest.Builder(ctx)
                                .data(coverUrl)
                                .crossfade(300)
                                .allowHardware(false)
                                .build(),
                            contentDescription = title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                            onState = { extractAmbientColorsAsync(coScope, it, ambientOut) },
                        )
                    } else {
                        Icon(
                            Icons.Default.MusicNote,
                            contentDescription = title,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.size(64.dp),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        EqBarsVisualizer(
            isPlaying = isPlaying,
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .height(34.dp),
            barColor = ambientVibrant.copy(alpha = 0.88f),
            accentColor = MaterialTheme.colorScheme.secondary,
        )
    }
}

@Composable
private fun LyricsPanel(
    lyrics: Lyrics?,
    positionFlow: StateFlow<Long>,
    coverUrl: String?,
    ambientDominant: Color,
    onSeek: (Long) -> Unit,
    onTap: () -> Unit,
    onPick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val surfaceBg = MaterialTheme.colorScheme.background
    Box(
        modifier = modifier.clickable(onClick = onTap),
        contentAlignment = Alignment.Center,
    ) {
        if (coverUrl != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AsyncImage(
                model = coverUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = 0.16f }
                    .blur(radius = 28.dp),
            )
        }
        // Theme-adaptive tinted veil so lyrics stay crisp in BOTH Dark and Light mode.
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            ambientDominant.copy(alpha = 0.16f),
                            surfaceBg.copy(alpha = 0.55f),
                            surfaceBg.copy(alpha = 0.72f),
                        ),
                    ),
                ),
        )
        if (lyrics == null || lyrics.isEmpty) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(24.dp),
            ) {
                Text(
                    stringResource(R.string.np_searching_lyrics),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge,
                )
                Spacer(Modifier.height(12.dp))
                TextButton(onClick = onPick) {
                    Text("手动匹配歌词")
                }
            }
        } else {
            SyncedLyricsView(lyrics, positionFlow, onSeek)
            Surface(
                onClick = onPick,
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp),
            ) {
                Text(
                    "重新匹配",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun SyncedLyricsView(
    lyrics: Lyrics,
    positionFlow: StateFlow<Long>,
    onSeek: (Long) -> Unit,
) {
    val positionMs by positionFlow.collectAsStateWithLifecycle()
    val active = if (!lyrics.isSynced) -1 else {
        var idx = -1
        for (i in lyrics.lines.indices) {
            val t = lyrics.lines[i].timeMs ?: continue
            if (t <= positionMs) idx = i else break
        }
        idx
    }

    val listState = rememberLazyListState()
    var viewportHeightPx by remember { mutableIntStateOf(600) }
    var userInteractedAt by remember { mutableLongStateOf(0L) }

    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) {
            userInteractedAt = System.currentTimeMillis()
        }
    }

    LaunchedEffect(active) {
        if (active < 0) return@LaunchedEffect
        val sinceScroll = System.currentTimeMillis() - userInteractedAt
        if (sinceScroll < 3_000L) return@LaunchedEffect
        val centerOffset = -(viewportHeightPx / 3)
        runCatching { listState.animateScrollToItem(active, scrollOffset = centerOffset) }
    }

    // Apple-Music style vertical edge fade mask (top & bottom).
    val fadeBrush = remember {
        Brush.verticalGradient(
            0.0f to Color.Transparent,
            0.12f to Color.Black,
            0.88f to Color.Black,
            1.0f to Color.Transparent,
        )
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { viewportHeightPx = it.height }
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                drawRect(brush = fadeBrush, blendMode = BlendMode.DstIn)
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        contentPadding = PaddingValues(vertical = 140.dp),
    ) {
        itemsIndexed(
            items = lyrics.lines,
            key = { index, item -> "${item.timeMs ?: -1}:$index" },
        ) { i, line ->
            LyricLineRow(
                text = line.text,
                isActive = i == active,
                distance = if (active < 0) 99 else abs(i - active),
                onClick = {
                    userInteractedAt = 0L
                    line.timeMs?.let(onSeek)
                },
            )
        }
    }
}

@Composable
private fun LyricLineRow(
    text: String,
    isActive: Boolean,
    distance: Int,
    onClick: () -> Unit,
) {
    val scale by animateFloatAsState(
        targetValue = if (isActive) 1.06f else 1f,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = 360f),
        label = "lyric-scale",
    )
    val targetAlpha = when {
        isActive -> 1f
        distance == 1 -> 0.72f
        distance == 2 -> 0.48f
        distance <= 5 -> 0.30f
        else -> 0.18f
    }
    val alpha by animateFloatAsState(targetAlpha, tween(280), label = "lyric-alpha")
    val baseColor = if (isActive) MaterialTheme.colorScheme.primary
    else MaterialTheme.colorScheme.onSurface
    val color by animateColorAsState(baseColor, tween(280), label = "lyric-color")

    Text(
        text = text,
        style = if (isActive) MaterialTheme.typography.headlineSmall
        else MaterialTheme.typography.titleMedium,
        fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
        color = color.copy(alpha = alpha),
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 10.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
    )
}

@Composable
private fun QualityPill(
    kind: StreamKind,
    quality: PlaybackQualityState,
    song: Song?,
    onClick: () -> Unit,
) {
    val observed = quality.observed
    val warnLossy = quality.losslessDowngradeWarning
    val label = buildString {
        if (warnLossy) append("⚠ ")
        append(kind.badge)
        when {
            observed?.formatLabel != null -> {
                append(" · ").append(observed.formatLabel)
                val obsKbps = observed.bitrateBps?.takeIf { it > 0 }?.div(1000)
                if (obsKbps != null && obsKbps > 0) append(" · ${obsKbps}k")
            }
            kind == StreamKind.Transcoded -> {
                quality.requestedMaxBitRateKbps?.takeIf { it > 0 }?.let { append(" · ≤${it}k") }
            }
            else -> {
                song?.suffix?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it.uppercase()) }
                song?.bitRate?.takeIf { it > 0 }?.let { append(" · ${it}k") }
            }
        }
    }
    val bg = when {
        warnLossy || kind == StreamKind.Transcoded -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.78f)
        kind == StreamKind.Original -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.78f)
        kind == StreamKind.Downloaded -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.85f)
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val fg = when {
        warnLossy || kind == StreamKind.Transcoded -> MaterialTheme.colorScheme.onErrorContainer
        kind == StreamKind.Original -> MaterialTheme.colorScheme.onPrimaryContainer
        kind == StreamKind.Downloaded -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = bg,
        border = BorderStroke(0.5.dp, fg.copy(alpha = 0.2f)),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}

@Composable
private fun StreamQualityDialog(
    song: Song?,
    kind: StreamKind,
    quality: PlaybackQualityState,
    onDismiss: () -> Unit,
) {
    val observed = quality.observed
    val policyLabel = when (quality.requestedPolicy) {
        QualityPolicy.Original -> "原始音质"
        QualityPolicy.LosslessPreferred -> "无损优先"
        QualityPolicy.MobileSmart -> "移动网络智能"
    }
    val requestModeLabel = when (quality.streamKind) {
        StreamKind.Downloaded -> "本地离线文件"
        StreamKind.Original -> if (quality.requestedFormat == "raw") "原始直推 (format=raw)" else "原始直推"
        StreamKind.Transcoded -> quality.requestedMaxBitRateKbps?.let { "请求转码上限 (≤${it} kbps)" } ?: "请求服务器转码"
        StreamKind.Unknown -> "未知"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("音频规格") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (quality.losslessDowngradeWarning) {
                    val warnText = if (quality.isConfirmedLossy) {
                        "已开启「无损优先」，但 Media3 实测解码输入为有损音频流（服务器转码或曲库源文件为有损）。"
                    } else {
                        "已开启「无损优先」，但当前请求带有转码码率上限（实际编码以解码器上报为准）。"
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                    ) {
                        Text(
                            warnText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }

                Text(
                    "请求策略",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
                QualityDetailLine("音质策略", policyLabel)
                QualityDetailLine("请求方式", requestModeLabel)
                if (kind != quality.streamKind) {
                    QualityDetailLine("当前判定", kind.badge)
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                Text(
                    "Media3 解码输入（非系统/DAC 输出）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
                if (observed == null) {
                    Text(
                        "等待解码器上报实际音频轨…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    observed.formatLabel?.let { QualityDetailLine("编码格式", it) }
                    observed.sampleMimeType?.let { QualityDetailLine("MIME", it) }
                    observed.sampleRateHz?.let {
                        QualityDetailLine("采样率", "${"%.1f".format(it / 1000.0)} kHz")
                    }
                    observed.bitDepth?.let { QualityDetailLine("位深", "$it-bit") }
                    observed.channelCount?.let {
                        QualityDetailLine("声道", if (it == 2) "立体声 (2ch)" else "${it}ch")
                    }
                    observed.bitrateBps?.takeIf { it > 0 }?.let {
                        QualityDetailLine("实测码率", "${it / 1000} kbps")
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                Text(
                    "曲库标签元数据",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
                song?.suffix?.takeIf { it.isNotBlank() }?.let {
                    QualityDetailLine("封装格式", it.uppercase())
                }
                song?.contentType?.takeIf { it.isNotBlank() }?.let {
                    QualityDetailLine("内容类型", it)
                }
                song?.sampleRate?.takeIf { it > 0 }?.let {
                    QualityDetailLine("采样率", "${"%.1f".format(it / 1000.0)} kHz")
                }
                song?.bitDepth?.takeIf { it > 0 }?.let {
                    QualityDetailLine("位深", "$it-bit")
                }
                song?.bitRate?.takeIf { it > 0 }?.let {
                    QualityDetailLine("码率", "$it kbps")
                }
                song?.channelCount?.takeIf { it > 0 }?.let {
                    QualityDetailLine("声道", if (it == 2) "立体声 (2ch)" else "${it}ch")
                }
                song?.size?.takeIf { it > 0 }?.let {
                    QualityDetailLine("文件大小", "${"%.1f".format(it / (1024.0 * 1024.0))} MB")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("好的") } },
    )
}

@Composable
private fun QualityDetailLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LyricsPickerSheet(
    state: LyricsPickerState,
    onDismiss: () -> Unit,
    onPick: (LyricsCandidateView) -> Unit,
    onSearch: (title: String, artist: String) -> Unit = { _, _ -> },
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                "选择歌词来源",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "歌曲名或歌手名有误？可在下方修改后重新搜索，选中即写入本地缓存。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))

            var editTitle by remember(state.queryTitle) { mutableStateOf(state.queryTitle) }
            var editArtist by remember(state.queryArtist) { mutableStateOf(state.queryArtist) }
            OutlinedTextField(
                value = editTitle,
                onValueChange = { editTitle = it },
                label = { Text("歌曲名") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = editArtist,
                onValueChange = { editArtist = it },
                label = { Text("歌手（可选）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { onSearch(editTitle, editArtist) },
                enabled = editTitle.isNotBlank() && !state.loading,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("重新搜索")
            }
            Spacer(Modifier.height(12.dp))
            if (state.loading) {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (state.candidates.isEmpty()) {
                Text(
                    "未找到候选歌词，可在「设置 → 歌词源」中开启更多来源。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp),
                )
            } else {
                LazyColumn(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                ) {
                    itemsIndexed(
                        items = state.candidates,
                        key = { idx, c -> "${c.source.name}-${c.title}-${c.lineCount}-$idx" },
                    ) { i, c ->
                        LyricsCandidateRow(c, onPick = { onPick(c) })
                        if (i < state.candidates.lastIndex) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun LyricsCandidateRow(
    c: LyricsCandidateView,
    onPick: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onPick)
            .padding(vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AssistChip(
                onClick = onPick,
                label = { Text(c.source.displayName, style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.height(28.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                c.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                "%.2f".format(c.score),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            ColaFormatters.joinMeta(
                c.artist,
                c.album,
                "${c.lineCount} 行",
                if (c.isSynced) "逐行同步" else "纯文本",
                c.durationSec?.let { "${it}s" },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (c.preview.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                c.preview,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueSheet(
    queue: List<Song>,
    currentSongId: String?,
    coverUrlFor: (String?) -> String?,
    onDismiss: () -> Unit,
    onRemove: (Int) -> Unit,
    onJump: (Int) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
        ) {
            Text(
                "播放队列（${queue.size}）",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(vertical = 8.dp),
            )
            if (queue.isEmpty()) {
                Text(
                    "队列为空",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp),
                )
            } else {
                LazyColumn(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 500.dp),
                ) {
                    itemsIndexed(
                        items = queue,
                        key = { idx, s -> "${s.id}-$idx" },
                    ) { i, s ->
                        val isCurrent = s.id == currentSongId
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                                    else Color.Transparent
                                )
                                .clickable { onJump(i) }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                        ) {
                            CoverArt(
                                url = coverUrlFor(s.coverArt),
                                contentDescription = s.title,
                                shape = RoundedCornerShape(6.dp),
                                iconSize = 18.dp,
                                modifier = Modifier.size(40.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (isCurrent) {
                                        Icon(
                                            Icons.Default.GraphicEq,
                                            contentDescription = "正在播放",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                    }
                                    Text(
                                        s.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (isCurrent) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    ColaFormatters.joinMeta(s.artist, s.album),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(onClick = { onRemove(i) }) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "从队列移除",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        if (i < queue.lastIndex) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SleepTimerSheet(
    deadline: Long?,
    onDismiss: () -> Unit,
    onPick: (Int) -> Unit,
    onEndOfSong: () -> Unit,
    onCancel: () -> Unit,
) {
    // Live 1-second tick so remaining countdown updates while sheet is open.
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(deadline) {
        if (deadline == null || deadline <= 0L) return@LaunchedEffect
        while (true) {
            nowMs = System.currentTimeMillis()
            if (nowMs >= deadline) break
            delay(1_000L)
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                "睡眠定时",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            if (deadline != null) {
                val statusText = if (deadline == -1L) {
                    "将在当前歌曲结束时暂停"
                } else {
                    val remSec = ((deadline - nowMs) / 1000L).coerceAtLeast(0L).toInt()
                    "剩余 ${ColaFormatters.formatSeconds(remSec)} 后暂停"
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        statusText,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    TextButton(onClick = onCancel) { Text("取消定时") }
                }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
            listOf(15, 30, 45, 60, 90).forEach { m ->
                TextButton(
                    onClick = { onPick(m) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("$m 分钟") }
            }
            TextButton(
                onClick = onEndOfSong,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("当前歌曲结束后暂停") }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddToPlaylistSheet(
    state: PlaylistsSheetState,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
    onCreate: (String) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                "加入歌单",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            state.message?.let {
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            var newName by remember { mutableStateOf("") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("新建歌单") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { onCreate(newName); newName = "" },
                    enabled = newName.isNotBlank(),
                ) { Text("创建") }
            }
            Spacer(Modifier.height(12.dp))
            if (state.loading) {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (state.playlists.isEmpty()) {
                Text(
                    "还没有歌单 — 在上方输入名称新建一个即可。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            } else {
                LazyColumn(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                ) {
                    itemsIndexed(
                        items = state.playlists,
                        key = { _, pl -> pl.id },
                    ) { i, pl ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPick(pl.id) }
                                .padding(vertical = 12.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    pl.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${pl.songCount} 首",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(
                                Icons.AutoMirrored.Filled.PlaylistAdd,
                                contentDescription = "加入 ${pl.name}",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                        if (i < state.playlists.lastIndex) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
