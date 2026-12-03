package com.gdrivestream.audio.data

import android.content.Context
import com.gdrivestream.audio.BuildConfig
import com.gdrivestream.audio.model.DriveCreds
import com.gdrivestream.audio.model.LanConfig
import com.gdrivestream.audio.model.SyncState
import com.gdrivestream.audio.model.UserPrefs
import org.json.JSONObject

data class OAuthAppConfig(
    val webClientId: String = BuildConfig.GDS_DEFAULT_WEB_CLIENT_ID,
    val webClientSecret: String = BuildConfig.GDS_DEFAULT_WEB_CLIENT_SECRET,
    val tokenProxyUrl: String = BuildConfig.GDS_DEFAULT_TOKEN_PROXY_URL,
    val desktopClientId: String = "",
    val desktopClientSecret: String = "",
)

class PrefsStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)

    fun loadCreds(): DriveCreds? {
        val raw = prefs.getString(KEY_CREDS, null) ?: return null
        return runCatching { DriveCreds.fromJson(JSONObject(raw)) }.getOrNull()
    }

    fun saveCreds(creds: DriveCreds?) {
        prefs.edit().apply {
            if (creds == null) remove(KEY_CREDS)
            else putString(KEY_CREDS, creds.toJson().toString())
        }.apply()
    }

    fun loadLan(): LanConfig? {
        val raw = prefs.getString(KEY_LAN, null) ?: return null
        return runCatching { LanConfig.fromJson(JSONObject(raw)) }.getOrNull()
    }

    fun saveLan(lan: LanConfig?) {
        prefs.edit().apply {
            if (lan == null) remove(KEY_LAN)
            else putString(KEY_LAN, lan.toJson().toString())
        }.apply()
    }

    fun loadState(): SyncState {
        val raw = prefs.getString(KEY_STATE, null) ?: return SyncState()
        return runCatching { SyncState.fromJson(JSONObject(raw)) }.getOrDefault(SyncState())
    }

    fun saveState(state: SyncState) {
        prefs.edit().putString(KEY_STATE, state.toPayloadJson().toString()).apply()
    }

    fun loadUserPrefs(): UserPrefs = UserPrefs(
        skipSeconds = prefs.getInt(KEY_SKIP_SECONDS, 30),
        smartRewind = prefs.getBoolean(KEY_SMART_REWIND, true),
        dailyGoalMinutes = prefs.getInt(KEY_DAILY_GOAL_MIN, 30).coerceIn(5, 360),
    )

    fun saveUserPrefs(userPrefs: UserPrefs) {
        prefs.edit()
            .putInt(KEY_SKIP_SECONDS, userPrefs.skipSeconds)
            .putBoolean(KEY_SMART_REWIND, userPrefs.smartRewind)
            .putInt(KEY_DAILY_GOAL_MIN, userPrefs.dailyGoalMinutes)
            .apply()
    }

    fun loadListeningStats(): ListeningStatsState {
        val raw = prefs.getString(KEY_LISTENING_STATS, null) ?: return ListeningStatsState()
        return runCatching { ListeningStatsState.fromJson(JSONObject(raw)) }.getOrDefault(ListeningStatsState())
    }

    fun saveListeningStats(stats: ListeningStatsState) {
        prefs.edit().putString(KEY_LISTENING_STATS, stats.toJson().toString()).apply()
    }

    fun loadOAuthAppConfig(): OAuthAppConfig = OAuthAppConfig(
        webClientId = prefs.getString(KEY_WEB_CID, null).orEmpty().ifBlank { BuildConfig.GDS_DEFAULT_WEB_CLIENT_ID },
        webClientSecret = prefs.getString(KEY_WEB_CSEC, null).orEmpty().ifBlank { BuildConfig.GDS_DEFAULT_WEB_CLIENT_SECRET },
        tokenProxyUrl = DriveCreds.normalizeProxyUrl(
            prefs.getString(KEY_PROXY_URL, null).orEmpty().ifBlank { BuildConfig.GDS_DEFAULT_TOKEN_PROXY_URL }
        ),
        desktopClientId = prefs.getString(KEY_DESK_CID, null).orEmpty(),
        desktopClientSecret = prefs.getString(KEY_DESK_CSEC, null).orEmpty(),
    )

    fun saveOAuthAppConfig(cfg: OAuthAppConfig) {
        prefs.edit()
            .putString(KEY_WEB_CID, cfg.webClientId.trim())
            .putString(KEY_WEB_CSEC, cfg.webClientSecret.trim())
            .putString(KEY_PROXY_URL, DriveCreds.normalizeProxyUrl(cfg.tokenProxyUrl))
            .putString(KEY_DESK_CID, cfg.desktopClientId.trim())
            .putString(KEY_DESK_CSEC, cfg.desktopClientSecret.trim())
            .apply()
    }

    companion object {
        private const val PREF_FILE = "gdrivestream_audio_store"
        private const val KEY_CREDS = "creds_v1"
        private const val KEY_LAN = "lan_v1"
        private const val KEY_STATE = "state_v1"
        private const val KEY_SKIP_SECONDS = "pref_skip_sec"
        private const val KEY_SMART_REWIND = "pref_smart_rewind"
        private const val KEY_DAILY_GOAL_MIN = "pref_daily_goal_min"
        private const val KEY_LISTENING_STATS = "listening_stats_v1"
        private const val KEY_WEB_CID = "oauth_web_cid"
        private const val KEY_WEB_CSEC = "oauth_web_csec"
        private const val KEY_PROXY_URL = "oauth_proxy_url"
        private const val KEY_DESK_CID = "oauth_desk_cid"
        private const val KEY_DESK_CSEC = "oauth_desk_csec"
    }
}
