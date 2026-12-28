package com.colamusic.core.network.bridge

import android.content.Context
import com.colamusic.core.network.SecurePrefs
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

data class BridgeConfig(
    val baseUrl: String = "",
    val apiKey: String = "",
    val enabled: Boolean = false,
    val autoSearchPtWhenMissing: Boolean = false,
    val useDicCoupon: Boolean = true,
) {
    val isConfigured: Boolean
        get() = enabled && baseUrl.trim().let {
            it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
        } && apiKey.isNotBlank()
}

@Singleton
class BridgeConfigStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs = SecurePrefs.open(context, PREF_FILE_NAME)

    private val _config = MutableStateFlow(load())
    val config: StateFlow<BridgeConfig> = _config.asStateFlow()

    fun current(): BridgeConfig = _config.value

    fun save(config: BridgeConfig) {
        val cleaned = config.copy(
            baseUrl = config.baseUrl.trim().trimEnd('/'),
            apiKey = config.apiKey.trim(),
        )
        prefs.edit()
            .putString(KEY_BASE_URL, cleaned.baseUrl)
            .putString(KEY_API_KEY, cleaned.apiKey)
            .putBoolean(KEY_ENABLED, cleaned.enabled)
            .putBoolean(KEY_AUTO_PT, cleaned.autoSearchPtWhenMissing)
            .putBoolean(KEY_DIC_COUPON, cleaned.useDicCoupon)
            .apply()
        _config.value = cleaned
    }

    fun clear() {
        prefs.edit().clear().apply()
        _config.value = BridgeConfig()
    }

    private fun load(): BridgeConfig = BridgeConfig(
        baseUrl = prefs.getString(KEY_BASE_URL, "") ?: "",
        apiKey = prefs.getString(KEY_API_KEY, "") ?: "",
        enabled = prefs.getBoolean(KEY_ENABLED, false),
        autoSearchPtWhenMissing = prefs.getBoolean(KEY_AUTO_PT, false),
        useDicCoupon = prefs.getBoolean(KEY_DIC_COUPON, true),
    )

    companion object {
        const val PREF_FILE_NAME = "cola_bridge_config"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_AUTO_PT = "auto_pt"
        private const val KEY_DIC_COUPON = "dic_coupon"
    }
}
