package com.colamusic.feature.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.colamusic.core.model.Album
import com.colamusic.core.model.Artist
import com.colamusic.core.ui.ColaFormatters
import com.colamusic.core.ui.CoverArt
import com.colamusic.core.ui.EmptyStateView
import com.colamusic.core.ui.SectionHeader
import com.colamusic.core.ui.SongRowSkeleton

@Composable
fun SearchScreen(
    onOpenNowPlaying: () -> Unit,
    onAlbumClick: (Album) -> Unit,
    onArtistClick: (Artist) -> Unit,
    vm: SearchViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val recent by vm.recentQueries.collectAsStateWithLifecycle()
    val currentSong by vm.currentSong.collectAsStateWithLifecycle()

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        Text(
            "搜索",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 10.dp),
        )

        OutlinedTextField(
            value = state.query,
            onValueChange = vm::updateQuery,
            placeholder = { Text("搜索歌曲、专辑、艺术家或拼音首字母") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = if (state.query.isNotEmpty()) {
                {
                    IconButton(onClick = { vm.updateQuery("") }) {
                        Icon(Icons.Default.Close, contentDescription = "清空")
                    }
                }
            } else null,
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        )

        if (state.busy) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(2.dp),
            )
        } else {
            Spacer(Modifier.height(8.dp))
        }

        val hasAnyResult = state.result.artists.isNotEmpty() ||
            state.result.albums.isNotEmpty() ||
            state.result.songs.isNotEmpty()

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            if (state.query.isBlank()) {
                if (recent.isNotEmpty()) {
                    item(key = "history-header") {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 8.dp, top = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Default.History,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "最近搜索",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { vm.clearRecent() }) { Text("清空") }
                        }
                    }
                    items(recent, key = { "h-$it" }) { q ->
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            headlineContent = {
                                Text(q, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            leadingContent = {
                                Icon(
                                    Icons.Default.History,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            trailingContent = {
                                IconButton(onClick = { vm.removeRecent(q) }) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = "移除",
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            },
                            modifier = Modifier.clickable { vm.runRecent(q) },
                        )
                    }
                } else {
                    item(key = "initial-empty") {
                        EmptyStateView(
                            icon = Icons.Default.Search,
                            title = "探索你的曲库",
                            subtitle = "支持简繁体自动匹配、拼音首字母检索与服务器端全文搜索。",
                        )
                    }
                }
            } else if (state.busy && !hasAnyResult) {
                items(5, key = { "skel-$it" }) { SongRowSkeleton() }
            } else if (state.searched && !hasAnyResult) {
                item(key = "no-results") {
                    EmptyStateView(
                        icon = Icons.Default.SearchOff,
                        title = "未找到「${state.query}」",
                        subtitle = "换个关键词或使用歌手/专辑拼音首字母试试。",
                    )
                }
            }

            if (state.result.artists.isNotEmpty()) {
                item(key = "sec-artists") {
                    SectionHeader("艺术家（${state.result.artists.size}）")
                }
                items(state.result.artists, key = { "a-${it.id}" }) { a ->
                    val cover = remember(a.coverArt) { vm.coverUrl(a.coverArt) }
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        headlineContent = {
                            Text(a.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        supportingContent = if (a.albumCount > 0) {
                            { Text("${a.albumCount} 张专辑") }
                        } else null,
                        leadingContent = {
                            CoverArt(
                                url = cover,
                                contentDescription = a.name,
                                shape = CircleShape,
                                placeholderIcon = Icons.Default.Person,
                                iconSize = 22.dp,
                                modifier = Modifier.size(44.dp),
                            )
                        },
                        modifier = Modifier.clickable { onArtistClick(a) },
                    )
                }
            }

            if (state.result.albums.isNotEmpty()) {
                item(key = "sec-albums") {
                    SectionHeader("专辑（${state.result.albums.size}）")
                }
                items(state.result.albums, key = { "al-${it.id}" }) { al ->
                    val cover = remember(al.coverArt) { vm.coverUrl(al.coverArt) }
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        headlineContent = {
                            Text(al.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        supportingContent = {
                            Text(
                                ColaFormatters.joinMeta(al.artist, al.year?.takeIf { it > 0 }?.toString()),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingContent = {
                            CoverArt(
                                url = cover,
                                contentDescription = al.name,
                                shape = RoundedCornerShape(8.dp),
                                placeholderIcon = Icons.Default.Album,
                                iconSize = 22.dp,
                                modifier = Modifier.size(46.dp),
                            )
                        },
                        modifier = Modifier.clickable { onAlbumClick(al) },
                    )
                }
            }

            if (state.result.songs.isNotEmpty()) {
                item(key = "sec-songs") {
                    SectionHeader("歌曲（${state.result.songs.size}）")
                }
                itemsIndexed(state.result.songs, key = { _, s -> "s-${s.id}" }) { idx, s ->
                    val cover = remember(s.coverArt) { vm.coverUrl(s.coverArt) }
                    val isPlaying = currentSong?.id == s.id
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                if (isPlaying) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                                else Color.Transparent
                            )
                            .clickable {
                                vm.playSong(idx)
                                onOpenNowPlaying()
                            }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CoverArt(
                            url = cover,
                            contentDescription = s.title,
                            shape = RoundedCornerShape(8.dp),
                            iconSize = 20.dp,
                            modifier = Modifier.size(46.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (isPlaying) {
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
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = if (isPlaying) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isPlaying) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            val meta = ColaFormatters.joinMeta(s.artist, s.album)
                            if (meta.isNotEmpty()) {
                                Text(
                                    meta,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (s.duration > 0) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                ColaFormatters.formatSeconds(s.duration),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}
