package com.colamusic.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.colamusic.core.common.Outcome
import com.colamusic.core.network.bridge.BridgeClient
import com.colamusic.core.network.bridge.BridgeConfig
import com.colamusic.core.network.bridge.BridgeConfigStore
import com.colamusic.core.network.bridge.BridgeStatusResponse
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class BridgeSettingsViewModel @Inject constructor(
    private val store: BridgeConfigStore,
    private val client: BridgeClient,
) : ViewModel() {

    private val initial = store.current()
    private val _state = MutableStateFlow(
        BridgeSettingsState(
            enabled = initial.enabled,
            baseUrl = initial.baseUrl,
            apiKey = initial.apiKey,
            autoSearchPtWhenMissing = initial.autoSearchPtWhenMissing,
            useDicCoupon = initial.useDicCoupon,
        )
    )
    val state: StateFlow<BridgeSettingsState> = _state.asStateFlow()

    fun setEnabled(v: Boolean) = _state.update { it.copy(enabled = v, savedNotice = null) }
    fun setBaseUrl(v: String) = _state.update { it.copy(baseUrl = v, savedNotice = null) }
    fun setApiKey(v: String) = _state.update { it.copy(apiKey = v, savedNotice = null) }
    fun setAutoSearchPt(v: Boolean) = _state.update { it.copy(autoSearchPtWhenMissing = v, savedNotice = null) }
    fun setUseDicCoupon(v: Boolean) = _state.update { it.copy(useDicCoupon = v, savedNotice = null) }

    fun save() {
        val s = _state.value
        store.save(s.toConfig())
        _state.update { it.copy(savedNotice = "已保存 fnOS Bridge 配置") }
    }

    fun testConnection() {
        val cfg = _state.value.toConfig().copy(enabled = true)
        viewModelScope.launch {
            _state.update { it.copy(testing = true, testError = null, status = null, savedNotice = null) }
            when (val res = client.status(overrideConfig = cfg)) {
                is Outcome.Success -> {
                    // Save automatically on successful connection so user doesn't forget
                    store.save(_state.value.toConfig().copy(enabled = true))
                    _state.update {
                        it.copy(
                            enabled = true,
                            testing = false,
                            status = res.value,
                            testError = null,
                            savedNotice = "连接成功并已保存配置",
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
        autoSearchPtWhenMissing = autoSearchPtWhenMissing,
        useDicCoupon = useDicCoupon,
    )
}

data class BridgeSettingsState(
    val enabled: Boolean = false,
    val baseUrl: String = "",
    val apiKey: String = "",
    val autoSearchPtWhenMissing: Boolean = true,
    val useDicCoupon: Boolean = true,
    val testing: Boolean = false,
    val status: BridgeStatusResponse? = null,
    val testError: String? = null,
    val savedNotice: String? = null,
)
