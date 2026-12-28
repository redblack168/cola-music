package com.colamusic.feature.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.colamusic.core.network.bridge.BridgeStatusResponse

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BridgeSettingsScreen(
    onBack: () -> Unit,
    vm: BridgeSettingsViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    var showKey by remember { mutableStateOf(false) }

    val pairingFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) vm.inspectPairingUri(uri)
    }

    // Host-only confirmation dialog (never displays API key)
    state.pendingImport?.let { pending ->
        AlertDialog(
            onDismissRequest = vm::dismissPendingImport,
            title = { Text("确认导入私有配置？") },
            text = {
                Text(
                    "目标主机：${pending.displayHost}\n\n" +
                        "确认后将加密保存至本机安全存储、启用 fnOS Bridge，并保持自动 PT 搜索关闭（仅手动点击「PT 搜索」时查询元数据），随后自动刷新在线状态。",
                )
            },
            confirmButton = {
                TextButton(onClick = vm::confirmPendingImport) { Text("确认导入") }
            },
            dismissButton = {
                TextButton(onClick = vm::dismissPendingImport) { Text("取消") }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("fnOS Bridge 设置", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Intro card
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.padding(14.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        Icons.Default.CloudQueue,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "可选服务：连接你的 fnOS 私有 Bridge，用于在搜索页手动点击「PT 搜索」时查询缺失音乐元数据（非手机离线下载）。不会自动上传普通搜索词，所有配置均以加密形式保存在本机。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Quick private JSON import card (no typing required)
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "快速导入私有配置",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "通过系统文件选择器导入小型配对 JSON 文件（包含 baseUrl 与 apiKey），免去手动输入。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = {
                            pairingFilePicker.launch(arrayOf("application/json", "text/plain", "*/*"))
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                    ) {
                        Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("导入私有配置")
                    }
                    state.importError?.let { err ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }

            // Manual connection config card
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { vm.setEnabled(!state.enabled) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "启用 fnOS Bridge",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "关闭时不会发出任何 Bridge 请求；自动 PT 搜索始终关闭",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = state.enabled, onCheckedChange = vm::setEnabled)
                    }

                    OutlinedTextField(
                        value = state.baseUrl,
                        onValueChange = vm::setBaseUrl,
                        label = { Text("Bridge 地址") },
                        placeholder = { Text("https://bridge.example.local:8765") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Next,
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    OutlinedTextField(
                        value = state.apiKey,
                        onValueChange = vm::setApiKey,
                        label = { Text("Bridge API Key") },
                        placeholder = { Text("与私有配置中的 apiKey 一致") },
                        singleLine = true,
                        visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showKey = !showKey }) {
                                Icon(
                                    if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (showKey) "隐藏" else "显示",
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        FilledTonalButton(
                            onClick = { vm.testConnection() },
                            enabled = !state.testing && state.baseUrl.isNotBlank() && state.apiKey.isNotBlank(),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp),
                        ) {
                            if (state.testing) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(16.dp),
                                )
                            } else {
                                Icon(Icons.Default.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(if (state.testing) "检测中…" else "刷新状态")
                        }

                        Button(
                            onClick = vm::save,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp),
                        ) {
                            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("保存配置")
                        }
                    }

                    state.savedNotice?.let { notice ->
                        Text(
                            notice,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    state.testError?.let { err ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }

            // Live status panel after testing / import
            state.status?.let { status ->
                BridgeLiveStatusCard(status)
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun BridgeLiveStatusCard(status: BridgeStatusResponse) {
    val hasDownloadCapabilities = status.selectedDownload || status.manualImport
    val isReadOnlyCatalog = !hasDownloadCapabilities && (
        status.version.startsWith("catalog-only", ignoreCase = true) ||
            (status.ok && !status.qbittorrentOk && !status.navidromeOk)
        )

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "连接状态",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )

            // 1. Bridge connection state — separate from site authorization and normal Navidrome login
            StatusRow(
                label = if (status.ok) "Bridge 已连接" else "Bridge 未就绪",
                ok = status.ok,
                detail = buildString {
                    if (status.version.isNotBlank()) append("版本：${status.version}")
                    if (isReadOnlyCatalog) {
                        if (isNotEmpty()) append(" · ")
                        append("只读元数据模式（独立于正常 Navidrome 曲库登录）")
                    } else if (hasDownloadCapabilities) {
                        val caps = buildList {
                            if (status.selectedDownload) add("选定下载")
                            if (status.manualImport) add("备用文件导入")
                        }
                        if (isNotEmpty()) append(" · ")
                        append("已启用：${caps.joinToString(" / ")}")
                    }
                }.ifBlank { if (status.ok) "服务在线" else "服务响应异常" },
            )

            if (!isReadOnlyCatalog && (status.qbittorrentOk || status.navidromeOk)) {
                if (status.qbittorrentOk) {
                    StatusRow(
                        label = "下载引擎",
                        ok = true,
                        detail = status.qbittorrentVersion?.takeIf { it.isNotBlank() } ?: "已连接",
                    )
                }
                if (status.navidromeOk) {
                    StatusRow(
                        label = "曲库索引联动",
                        ok = true,
                        detail = "已连接",
                    )
                }
            }

            // 2. Site status — show all four providers cleanly including friendly phone-only DIC Music
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            Text(
                "音源站点状态（独立于连接状态与曲库登录）",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            val displaySites = remember(status.sites) {
                val hasDic = status.sites.any { it.id.equals("dic", ignoreCase = true) }
                if (hasDic) {
                    status.sites
                } else {
                    status.sites + com.colamusic.core.network.bridge.BridgeSiteStatus(
                        id = "dic",
                        name = "DIC Music",
                        enabled = false,
                        ok = false,
                        message = "待登录 · 可在服务端浏览器登录，或通过搜索页「更多选项」导入已授权文件",
                    )
                }
            }
            displaySites.forEach { site ->
                val isNeutralBrowser = site.isPhoneOnly
                StatusRow(
                    label = site.name,
                    ok = if (isNeutralBrowser) true else (site.enabled && site.ok),
                    muted = !isNeutralBrowser && !site.enabled,
                    neutralBrowser = isNeutralBrowser,
                    detail = when {
                        site.message.isNotBlank() -> site.message
                        isNeutralBrowser -> "待在服务端浏览器中登录，或通过搜索页「更多选项」备用导入"
                        !site.enabled -> "未启用"
                        site.ok -> "正常"
                        else -> "未授权或暂不可用"
                    },
                )
            }
        }
    }
}

@Composable
private fun StatusRow(
    label: String,
    ok: Boolean,
    detail: String,
    muted: Boolean = false,
    neutralBrowser: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = when {
                neutralBrowser -> Icons.Default.OpenInBrowser
                ok -> Icons.Default.CheckCircle
                else -> Icons.Default.ErrorOutline
            },
            contentDescription = null,
            tint = when {
                neutralBrowser -> MaterialTheme.colorScheme.secondary
                ok -> MaterialTheme.colorScheme.primary
                muted -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                else -> MaterialTheme.colorScheme.error
            },
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
