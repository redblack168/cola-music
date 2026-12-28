package com.colamusic.feature.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.colamusic.core.common.IoDispatcher
import com.colamusic.core.common.Outcome
import com.colamusic.core.network.bridge.BridgeClient
import com.colamusic.core.network.bridge.BridgeConfig
import com.colamusic.core.network.bridge.BridgeConfigStore
import com.colamusic.core.network.bridge.BridgePairingParser
import com.colamusic.core.network.bridge.BridgeStatusResponse
import com.colamusic.core.network.bridge.ParsedBridgePairing
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import javax.inject.Inject

@HiltViewModel
class BridgeSettingsViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val store: BridgeConfigStore,
    private val client: BridgeClient,
    private val json: Json,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : ViewModel() {

    private val initial = store.current()
    private val _state = MutableStateFlow(
        BridgeSettingsState(
            enabled = initial.enabled,
            baseUrl = initial.baseUrl,
            apiKey = initial.apiKey,
            useDicCoupon = initial.useDicCoupon,
        )
    )
    val state: StateFlow<BridgeSettingsState> = _state.asStateFlow()

    fun setEnabled(v: Boolean) = _state.update { it.copy(enabled = v, savedNotice = null) }
    fun setBaseUrl(v: String) = _state.update { it.copy(baseUrl = v, savedNotice = null) }
    fun setApiKey(v: String) = _state.update { it.copy(apiKey = v, savedNotice = null) }
    fun setUseDicCoupon(v: Boolean) = _state.update { it.copy(useDicCoupon = v, savedNotice = null) }

    fun save() {
        val s = _state.value
        store.save(s.toConfig())
        _state.update { it.copy(savedNotice = "已保存 fnOS Bridge 配置") }
    }

    /**
     * Reads a small private pairing JSON file selected via Android's system document picker,
     * validates its size, URL origin, and API key, and stages it for host-only confirmation.
     */
    fun inspectPairingUri(uri: Uri) {
        viewModelScope.launch {
            _state.update { it.copy(importError = null, savedNotice = null, pendingImport = null) }
            val outcome = withContext(ioDispatcher) {
                val bytes = runCatching {
                    appContext.contentResolver.openInputStream(uri)?.use { stream ->
                        BridgePairingParser.readBoundedBytes(stream)
                    }
                }.getOrElse {
                    return@withContext Outcome.Failure(it, "无法读取所选文件")
                }
                if (bytes == null) {
                    return@withContext Outcome.Failure(
                        IllegalArgumentException("too large"),
                        "配置文件过大（最大 ${BridgePairingParser.MAX_BYTES} 字节）或无法打开",
                    )
                }
                BridgePairingParser.parse(bytes, json)
            }
            when (outcome) {
                is Outcome.Success -> _state.update {
                    it.copy(pendingImport = outcome.value, importError = null)
                }
                is Outcome.Failure -> _state.update {
                    it.copy(
                        pendingImport = null,
                        importError = outcome.message ?: "导入配置失败",
                    )
                }
            }
        }
    }

    fun dismissPendingImport() {
        _state.update { it.copy(pendingImport = null) }
    }

    /**
     * Confirms the staged pairing file: persists into SecurePrefs, enables Bridge,
     * forces automatic PT sharing OFF, and immediately refreshes connection status.
     */
    fun confirmPendingImport() {
        val pending = _state.value.pendingImport ?: return
        val newConfig = BridgeConfig(
            baseUrl = pending.baseUrl,
            apiKey = pending.apiKey,
            enabled = true,
            autoSearchPtWhenMissing = false,
            useDicCoupon = _state.value.useDicCoupon,
        )
        store.save(newConfig)
        _state.update {
            it.copy(
                enabled = true,
                baseUrl = newConfig.baseUrl,
                apiKey = newConfig.apiKey,
                pendingImport = null,
                importError = null,
                savedNotice = "已导入配置（主机：${pending.displayHost}），正在刷新状态…",
            )
        }
        testConnection(overrideConfig = newConfig)
    }

    fun testConnection(overrideConfig: BridgeConfig? = null) {
        val cfg = overrideConfig ?: _state.value.toConfig().copy(enabled = true)
        viewModelScope.launch {
            _state.update { it.copy(testing = true, testError = null, status = null) }
            when (val res = client.status(overrideConfig = cfg)) {
                is Outcome.Success -> {
                    store.save(cfg.copy(enabled = true, autoSearchPtWhenMissing = false))
                    _state.update {
                        it.copy(
                            enabled = true,
                            testing = false,
                            status = res.value,
                            testError = null,
                            savedNotice = "连接成功，状态已刷新",
                        )
                    }
                }
                is Outcome.Failure -> {
                    _state.update {
                        it.copy(
                            testing = false,
                            status = null,
                            testError = res.message ?: res.error.message ?: "连接失败",
                        )
                    }
                }
            }
        }
    }

    private fun BridgeSettingsState.toConfig(): BridgeConfig = BridgeConfig(
        baseUrl = baseUrl.trim().trimEnd('/'),
        apiKey = apiKey.trim(),
        enabled = enabled,
        autoSearchPtWhenMissing = false,
        useDicCoupon = useDicCoupon,
    )
}

data class BridgeSettingsState(
    val enabled: Boolean = false,
    val baseUrl: String = "",
    val apiKey: String = "",
    val useDicCoupon: Boolean = true,
    val testing: Boolean = false,
    val status: BridgeStatusResponse? = null,
    val testError: String? = null,
    val savedNotice: String? = null,
    val pendingImport: ParsedBridgePairing? = null,
    val importError: String? = null,
)
