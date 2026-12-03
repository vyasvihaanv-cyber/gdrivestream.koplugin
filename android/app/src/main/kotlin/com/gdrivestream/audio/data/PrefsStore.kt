package com.gdrivestream.audio.data

import android.content.Context
import com.gdrivestream.audio.model.DriveCreds
import com.gdrivestream.audio.model.LanConfig
import com.gdrivestream.audio.model.SyncState
import com.gdrivestream.audio.model.UserPrefs
import org.json.JSONObject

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
    )

    fun saveUserPrefs(userPrefs: UserPrefs) {
        prefs.edit()
            .putInt(KEY_SKIP_SECONDS, userPrefs.skipSeconds)
            .putBoolean(KEY_SMART_REWIND, userPrefs.smartRewind)
            .apply()
    }

    companion object {
        private const val PREF_FILE = "gdrivestream_audio_store"
        private const val KEY_CREDS = "creds_v1"
        private const val KEY_LAN = "lan_v1"
        private const val KEY_STATE = "state_v1"
        private const val KEY_SKIP_SECONDS = "pref_skip_sec"
        private const val KEY_SMART_REWIND = "pref_smart_rewind"
    }
}
