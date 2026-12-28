package com.colamusic.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.colamusic.core.model.QualityPolicy

private const val DIAGNOSTICS_TAP_COUNT = 7

@Composable
fun SettingsScreen(
    onLoggedOut: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenTheme: () -> Unit,
    onOpenLanguage: () -> Unit,
    onOpenBridge: () -> Unit = {},
    onCheckForUpdate: () -> Unit = {},
    allowInAppUpdate: Boolean = true,
    vm: SettingsViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    var versionTapCount by remember { mutableIntStateOf(0) }
    var showSignOutConfirm by remember { mutableStateOf(false) }
    var showNeteaseConfirm by remember { mutableStateOf(false) }
    var showQQConfirm by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val versionName = remember(context) {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: ""
    }

    if (showSignOutConfirm) {
        AlertDialog(
            onDismissRequest = { showSignOutConfirm = false },
            title = { Text("退出登录？") },
            text = { Text("退出后将清除当前服务器凭证，你可以随时重新登录或切换其他音乐服务器。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showSignOutConfirm = false
                        vm.logout(onLoggedOut)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("退出登录") }
            },
            dismissButton = {
                TextButton(onClick = { showSignOutConfirm = false }) { Text("取消") }
            },
        )
    }

    if (showNeteaseConfirm) {
        UnofficialProviderDialog(
            providerName = "网易云音乐",
            onConfirm = {
                vm.setNeteaseLyrics(true)
                showNeteaseConfirm = false
            },
            onDismiss = { showNeteaseConfirm = false },
        )
    }
    if (showQQConfirm) {
        UnofficialProviderDialog(
            providerName = "QQ 音乐",
            onConfirm = {
                vm.setQQLyrics(true)
                showQQConfirm = false
            },
            onDismiss = { showQQConfirm = false },
        )
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(
            "设置",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(14.dp))

        // Active server / account card
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(44.dp),
                ) {
                    androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.CloudDone,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            state.username ?: "未登录",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                        ) {
                            Text(
                                state.serverType.displayName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        state.serverUrl ?: "未连接服务器",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // Appearance & General
        SettingsSectionLabel("外观与管理")
        SettingsCard {
            NavigationSettingRow(
                icon = Icons.Default.Palette,
                title = "颜色与外观",
                subtitle = "深浅色模式及 7 套配色主题",
                onClick = onOpenTheme,
            )
            CardDivider()
            NavigationSettingRow(
                icon = Icons.Default.Translate,
                title = "语言 · Language",
                subtitle = "简体中文 / 繁體中文 / English",
                onClick = onOpenLanguage,
            )
            CardDivider()
            NavigationSettingRow(
                icon = Icons.Default.Download,
                title = "离线下载管理",
                subtitle = "查看已下载歌曲与存储上限",
                onClick = onOpenDownloads,
            )
            CardDivider()
            NavigationSettingRow(
                icon = Icons.Default.CloudDownload,
                title = "fnOS 云端搜歌与下载",
                subtitle = if (state.bridgeConfigured) {
                    "已连接 · ${state.bridgeUrl ?: "fnOS Bridge"}"
                } else {
                    "搜索 DIC / M-Team / 52PT / 1PTBA 推送至 qBittorrent"
                },
                onClick = onOpenBridge,
            )
        }

        // Playback quality
        SettingsSectionLabel("播放质量与缓存")
        SettingsCard {
            QualityOption(
                QualityPolicy.Original,
                "原始音质（推荐）",
                "始终请求 format=raw，禁用服务器转码",
                state.policy,
                vm::setPolicy,
            )
            CardDivider()
            QualityOption(
                QualityPolicy.LosslessPreferred,
                "无损优先",
                "与原始音质等效；若服务器被迫降级会提示",
                state.policy,
                vm::setPolicy,
            )
            CardDivider()
            QualityOption(
                QualityPolicy.MobileSmart,
                "移动网络智能",
                "Wi-Fi 原始 / 移动数据 320kbps 智能切换",
                state.policy,
                vm::setPolicy,
            )
            CardDivider()
            SwitchSettingRow(
                title = "移动数据也允许原始音质",
                subtitle = "打开后，智能模式在流量下也会直推无损",
                checked = state.allowMobileOriginal,
                onCheckedChange = vm::setAllowMobileOriginal,
            )
            CardDivider()
            SwitchSettingRow(
                title = "仅 Wi-Fi 下载缓存",
                subtitle = "避免移动流量消耗，默认开启",
                checked = state.wifiOnlyCache,
                onCheckedChange = vm::setWifiOnlyCache,
            )
        }

        // Lyrics sources
        SettingsSectionLabel("歌词来源")
        Text(
            "建议保留前两项。后两项为非官方公开接口，默认关闭。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        )
        Spacer(Modifier.height(6.dp))
        SettingsCard {
            SwitchSettingRow(
                title = "Navidrome / OpenSubsonic",
                subtitle = "服务器内置结构化歌词（推荐）",
                checked = state.lyricsNavidrome,
                onCheckedChange = vm::setNavidromeLyrics,
            )
            CardDivider()
            SwitchSettingRow(
                title = "LRCLIB",
                subtitle = "公开免费社区歌词库，欧美流行覆盖全",
                checked = state.lyricsLrclib,
                onCheckedChange = vm::setLrclibLyrics,
            )
            CardDivider()
            SwitchSettingRow(
                title = "网易云音乐（非官方）",
                subtitle = "覆盖最全的华语歌词源",
                checked = state.lyricsNetease,
                onCheckedChange = { checked ->
                    if (checked) showNeteaseConfirm = true else vm.setNeteaseLyrics(false)
                },
            )
            CardDivider()
            SwitchSettingRow(
                title = "QQ 音乐（非官方）",
                subtitle = "华语曲库补充来源",
                checked = state.lyricsQQ,
                onCheckedChange = { checked ->
                    if (checked) showQQConfirm = true else vm.setQQLyrics(false)
                },
            )
        }

        // Lockscreen / Dynamic Island
        SettingsSectionLabel("锁屏与灵动岛")
        SettingsCard {
            SwitchSettingRow(
                title = "锁屏显示实时歌词",
                subtitle = "将同步歌词行实时写入媒体通知，锁屏、灵动岛与外屏均可见。",
                checked = state.lyricsInNotification,
                onCheckedChange = vm::setLyricsInNotification,
            )
        }

        Spacer(Modifier.height(20.dp))
        if (allowInAppUpdate) {
            FilledTonalButton(
                onClick = onCheckForUpdate,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
            ) {
                Icon(Icons.Default.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("检查更新")
            }
            Spacer(Modifier.height(10.dp))
        }
        OutlinedButton(
            onClick = { showSignOutConfirm = true },
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.55f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp),
        ) {
            Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("退出登录")
        }

        Spacer(Modifier.height(22.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    versionTapCount += 1
                    if (versionTapCount >= DIAGNOSTICS_TAP_COUNT) {
                        versionTapCount = 0
                        onOpenDiagnostics()
                    }
                }
                .padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "可乐音乐 v$versionName · MIT License",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (versionTapCount in 3..6) {
                Spacer(Modifier.height(2.dp))
                Text(
                    "再点 ${DIAGNOSTICS_TAP_COUNT - versionTapCount} 次打开诊断面板",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun SettingsSectionLabel(text: String) {
    Spacer(Modifier.height(18.dp))
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
    )
}

@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(content = content)
    }
}

@Composable
private fun CardDivider() {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}

@Composable
private fun NavigationSettingRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    ListItem(
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        leadingContent = {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        },
        headlineContent = { Text(title, fontWeight = FontWeight.Medium) },
        supportingContent = { Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingContent = {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun SwitchSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    ListItem(
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle) },
        trailingContent = {
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        },
        modifier = Modifier.clickable { onCheckedChange(!checked) },
    )
}

@Composable
private fun UnofficialProviderDialog(
    providerName: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("开启 $providerName 歌词源？") },
        text = {
            Text(
                "$providerName 的歌词接口并未公开授权，可能违反其服务条款，接口也可能随时变更或失效。开启代表你接受由此带来的风险。",
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("我了解并开启") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun QualityOption(
    option: QualityPolicy,
    title: String,
    desc: String,
    current: QualityPolicy,
    onSelect: (QualityPolicy) -> Unit,
) {
    ListItem(
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        headlineContent = { Text(title) },
        supportingContent = { Text(desc) },
        leadingContent = {
            RadioButton(selected = current == option, onClick = null)
        },
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onSelect(option) },
    )
}
