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
    val dropboxAppKey: String = BuildConfig.GDS_DEFAULT_DROPBOX_APP_KEY,
    val onedriveClientId: String = BuildConfig.GDS_DEFAULT_ONEDRIVE_CLIENT_ID,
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

    fun loadSavedAccounts(): List<DriveCreds> {
        val rawArr = prefs.getString(KEY_ACCOUNTS, null)
        if (!rawArr.isNullOrBlank()) {
            val parsed = runCatching {
                val arr = org.json.JSONArray(rawArr)
                buildList {
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { obj ->
                            val c = DriveCreds.fromJson(obj)
                            if (c.hasValidAuth()) add(c)
                        }
                    }
                }
            }.getOrNull()
            if (parsed != null) return parsed
        }
        val single = loadCreds()?.takeIf { it.hasValidAuth() }
        return if (single != null) listOf(single) else emptyList()
    }

    fun saveAccountsList(accounts: List<DriveCreds>) {
        val arr = org.json.JSONArray()
        accounts.forEach { arr.put(it.toJson()) }
        prefs.edit().putString(KEY_ACCOUNTS, arr.toString()).apply()
    }

    fun upsertAccount(creds: DriveCreds, activate: Boolean = true): List<DriveCreds> {
        val eid = creds.effectiveAccountId()
        val withId = creds.copy(accountId = eid)
        val current = loadSavedAccounts().toMutableList()
        val idx = current.indexOfFirst { it.effectiveAccountId() == eid }
        if (idx >= 0) {
            current[idx] = withId
        } else {
            current.add(0, withId)
        }
        saveAccountsList(current)
        if (activate) {
            saveCreds(withId)
        }
        return current
    }

    fun switchActiveAccount(accountId: String): DriveCreds? {
        val target = loadSavedAccounts().firstOrNull { it.effectiveAccountId() == accountId } ?: return null
        saveCreds(target)
        return target
    }

    fun removeAccount(accountId: String): Pair<List<DriveCreds>, DriveCreds?> {
        val current = loadSavedAccounts().filterNot { it.effectiveAccountId() == accountId }
        saveAccountsList(current)
        val active = loadCreds()
        val nextActive = if (active == null || active.effectiveAccountId() == accountId) {
            val replacement = current.firstOrNull()
            saveCreds(replacement)
            replacement
        } else {
            active
        }
        return current to nextActive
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
        boostDb = prefs.getInt(KEY_BOOST_DB, 0).coerceIn(0, 12),
        skipSilence = prefs.getBoolean(KEY_SKIP_SILENCE, false),
        offlineWifiOnly = prefs.getBoolean(KEY_OFFLINE_WIFI_ONLY, true),
        autoDeleteOfflineOnFinish = prefs.getBoolean(KEY_AUTO_DELETE_OFFLINE, false),
        autoFetchCovers = prefs.getBoolean(KEY_AUTO_FETCH_COVERS, true),
        themeMode = prefs.getString(KEY_THEME_MODE, com.gdrivestream.audio.model.ThemeMode.DARK.id)
            ?: com.gdrivestream.audio.model.ThemeMode.DARK.id,
        shakeToExtendSleep = prefs.getBoolean(KEY_SHAKE_SLEEP, false),
    )

    fun saveUserPrefs(userPrefs: UserPrefs) {
        prefs.edit()
            .putInt(KEY_SKIP_SECONDS, userPrefs.skipSeconds)
            .putBoolean(KEY_SMART_REWIND, userPrefs.smartRewind)
            .putInt(KEY_DAILY_GOAL_MIN, userPrefs.dailyGoalMinutes)
            .putInt(KEY_BOOST_DB, userPrefs.boostDb.coerceIn(0, 12))
            .putBoolean(KEY_SKIP_SILENCE, userPrefs.skipSilence)
            .putBoolean(KEY_OFFLINE_WIFI_ONLY, userPrefs.offlineWifiOnly)
            .putBoolean(KEY_AUTO_DELETE_OFFLINE, userPrefs.autoDeleteOfflineOnFinish)
            .putBoolean(KEY_AUTO_FETCH_COVERS, userPrefs.autoFetchCovers)
            .putString(KEY_THEME_MODE, userPrefs.themeMode)
            .putBoolean(KEY_SHAKE_SLEEP, userPrefs.shakeToExtendSleep)
            .apply()
    }

    fun loadOfflineBooks(): Map<String, com.gdrivestream.audio.model.OfflineBookRecord> {
        val raw = prefs.getString(KEY_OFFLINE_BOOKS, null) ?: return emptyMap()
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        val out = linkedMapOf<String, com.gdrivestream.audio.model.OfflineBookRecord>()
        for (k in obj.keys()) {
            val recObj = obj.optJSONObject(k) ?: continue
            com.gdrivestream.audio.model.OfflineBookRecord.fromJson(k, recObj)?.let { out[k] = it }
        }
        return out
    }

    fun saveOfflineBooks(books: Map<String, com.gdrivestream.audio.model.OfflineBookRecord>) {
        val root = JSONObject()
        for ((k, rec) in books) root.put(k, rec.toJson())
        prefs.edit().putString(KEY_OFFLINE_BOOKS, root.toString()).apply()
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
        dropboxAppKey = prefs.getString(KEY_DBX_APP_KEY, null).orEmpty().ifBlank { BuildConfig.GDS_DEFAULT_DROPBOX_APP_KEY },
        onedriveClientId = prefs.getString(KEY_OD_CID, null).orEmpty().ifBlank { BuildConfig.GDS_DEFAULT_ONEDRIVE_CLIENT_ID },
    )

    fun saveOAuthAppConfig(cfg: OAuthAppConfig) {
        prefs.edit()
            .putString(KEY_WEB_CID, cfg.webClientId.trim())
            .putString(KEY_WEB_CSEC, cfg.webClientSecret.trim())
            .putString(KEY_PROXY_URL, DriveCreds.normalizeProxyUrl(cfg.tokenProxyUrl))
            .putString(KEY_DESK_CID, cfg.desktopClientId.trim())
            .putString(KEY_DESK_CSEC, cfg.desktopClientSecret.trim())
            .putString(KEY_DBX_APP_KEY, cfg.dropboxAppKey.trim())
            .putString(KEY_OD_CID, cfg.onedriveClientId.trim())
            .apply()
    }

    companion object {
        private const val PREF_FILE = "gdrivestream_audio_store"
        private const val KEY_CREDS = "creds_v1"
        private const val KEY_ACCOUNTS = "accounts_v1"
        private const val KEY_LAN = "lan_v1"
        private const val KEY_STATE = "state_v1"
        private const val KEY_SKIP_SECONDS = "pref_skip_sec"
        private const val KEY_SMART_REWIND = "pref_smart_rewind"
        private const val KEY_DAILY_GOAL_MIN = "pref_daily_goal_min"
        private const val KEY_BOOST_DB = "pref_boost_db"
        private const val KEY_SKIP_SILENCE = "pref_skip_silence"
        private const val KEY_OFFLINE_WIFI_ONLY = "pref_offline_wifi_only"
        private const val KEY_AUTO_DELETE_OFFLINE = "pref_auto_delete_offline"
        private const val KEY_AUTO_FETCH_COVERS = "pref_auto_fetch_covers"
        private const val KEY_THEME_MODE = "pref_theme_mode"
        private const val KEY_SHAKE_SLEEP = "pref_shake_sleep"
        private const val KEY_OFFLINE_BOOKS = "offline_books_v1"
        private const val KEY_LISTENING_STATS = "listening_stats_v1"
        private const val KEY_WEB_CID = "oauth_web_cid"
        private const val KEY_WEB_CSEC = "oauth_web_csec"
        private const val KEY_PROXY_URL = "oauth_proxy_url"
        private const val KEY_DESK_CID = "oauth_desk_cid"
        private const val KEY_DESK_CSEC = "oauth_desk_csec"
        private const val KEY_DBX_APP_KEY = "oauth_dbx_app_key"
        private const val KEY_OD_CID = "oauth_onedrive_cid"
    }
}
