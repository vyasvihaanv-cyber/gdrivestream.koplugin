package com.gdrivestream.audio.data

import com.gdrivestream.audio.model.ChapterInfo
import com.gdrivestream.audio.model.DriveCreds
import com.gdrivestream.audio.model.DriveItem
import com.gdrivestream.audio.model.LanConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException

data class PairingResponse(
    val pairing: DriveCreds?,
    val pwaUrl: String?,
)

data class SetupInfoResponse(
    val role: String,
    val configured: Boolean,
)

data class LanSyncResponse(
    val cloudSynced: Boolean,
    val stateJson: JSONObject,
)

class KindleLanClient(
    private val http: OkHttpClient,
) {
    fun buildStreamUrl(lan: LanConfig, trackId: String): String =
        "${lan.baseUrl}/stream?id=${DriveApiClient.urlEncode(trackId)}&pin=${DriveApiClient.urlEncode(lan.pin)}"

    suspend fun probeSetupInfo(lan: LanConfig): SetupInfoResponse? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${lan.baseUrl}/api/setup_info?pin=${DriveApiClient.urlEncode(lan.pin)}")
            .get()
            .build()
        runCatching {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val raw = resp.body?.string().orEmpty()
                val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@use null
                if (!obj.optBoolean("ok", false)) return@use null
                SetupInfoResponse(
                    role = obj.optString("role", "setup"),
                    configured = obj.optBoolean("configured", false),
                )
            }
        }.getOrNull()
    }

    suspend fun pushCredentialsToSetup(lan: LanConfig, creds: DriveCreds): String = withContext(Dispatchers.IO) {
        val bodyJson = creds.toJson().apply {
            if (!has("folder_url")) put("folder_url", creds.rootFolderId)
        }
        val req = Request.Builder()
            .url("${lan.baseUrl}/api/config?pin=${DriveApiClient.urlEncode(lan.pin)}")
            .post(bodyJson.toString().toRequestBody("application/json; charset=UTF-8".toMediaType()))
            .build()
        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val obj = runCatching { JSONObject(raw) }.getOrNull()
            if (!resp.isSuccessful || obj == null || !obj.optBoolean("ok", false)) {
                throw IOException(obj?.optString("error") ?: "Kindle rejected credentials (HTTP ${resp.code})")
            }
            obj.optString("message", "Saved to Kindle").ifBlank { "Saved to Kindle" }
        }
    }

    suspend fun fetchPairing(lan: LanConfig): PairingResponse = withContext(Dispatchers.IO) {
        val obj = getJson("${lan.baseUrl}/api/pairing?pin=${DriveApiClient.urlEncode(lan.pin)}")
        if (!obj.optBoolean("ok", false)) {
            throw IOException(obj.optString("error", "Kindle pairing failed"))
        }
        val pairingObj = obj.optJSONObject("pairing")
        PairingResponse(
            pairing = pairingObj?.let { DriveCreds.fromJson(it) },
            pwaUrl = obj.optString("pwa_url", "").ifBlank { null },
        )
    }

    suspend fun fetchState(lan: LanConfig, pullCloud: Boolean = true): JSONObject = withContext(Dispatchers.IO) {
        val cloudParam = if (pullCloud) "&cloud=1" else ""
        val obj = getJson("${lan.baseUrl}/api/state?pin=${DriveApiClient.urlEncode(lan.pin)}$cloudParam")
        if (!obj.optBoolean("ok", false)) {
            throw IOException(obj.optString("error", "Kindle state request failed"))
        }
        obj
    }

    suspend fun postSync(lan: LanConfig, payload: JSONObject): LanSyncResponse = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${lan.baseUrl}/api/sync?pin=${DriveApiClient.urlEncode(lan.pin)}")
            .post(payload.toString().toRequestBody("application/json; charset=UTF-8".toMediaType()))
            .build()
        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val obj = runCatching { JSONObject(raw) }.getOrNull()
            if (!resp.isSuccessful || obj == null || !obj.optBoolean("ok", false)) {
                throw IOException(obj?.optString("error") ?: "Kindle sync failed (HTTP ${resp.code})")
            }
            LanSyncResponse(
                cloudSynced = obj.optBoolean("cloud_synced", false),
                stateJson = obj.optJSONObject("state") ?: JSONObject(),
            )
        }
    }

    suspend fun listFolder(lan: LanConfig, folderId: String, searchQuery: String = ""): List<DriveItem> =
        withContext(Dispatchers.IO) {
            val qs = if (searchQuery.isNotBlank()) {
                "q=${DriveApiClient.urlEncode(searchQuery)}"
            } else {
                "folder_id=${DriveApiClient.urlEncode(folderId.ifBlank { "root" })}"
            }
            val obj = getJson("${lan.baseUrl}/api/list?pin=${DriveApiClient.urlEncode(lan.pin)}&$qs")
            if (!obj.optBoolean("ok", false)) {
                throw IOException(obj.optString("error", "Kindle list failed"))
            }
            val arr = obj.optJSONArray("files")
            val out = mutableListOf<DriveItem>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { out.add(DriveItem.fromCompanionJson(it)) }
                }
            }
            out
        }

    suspend fun fetchChapters(lan: LanConfig, trackId: String): List<ChapterInfo> = withContext(Dispatchers.IO) {
        val obj = getJson("${lan.baseUrl}/api/chapters?id=${DriveApiClient.urlEncode(trackId)}&pin=${DriveApiClient.urlEncode(lan.pin)}")
        val arr = obj.optJSONArray("chapters") ?: return@withContext emptyList()
        buildList {
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                add(
                    ChapterInfo(
                        title = c.optString("title", "Chapter ${i + 1}").ifBlank { "Chapter ${i + 1}" },
                        startSeconds = c.optDouble("start", 0.0),
                    )
                )
            }
        }
    }

    suspend fun fetchCoverBytes(lan: LanConfig, trackId: String): ByteArray? = withContext(Dispatchers.IO) {
        val url = "${lan.baseUrl}/api/cover?id=${DriveApiClient.urlEncode(trackId)}&pin=${DriveApiClient.urlEncode(lan.pin)}"
        val req = Request.Builder().url(url).get().build()
        runCatching {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.bytes()?.takeIf { it.size in 32..(4 * 1024 * 1024) }
            }
        }.getOrNull()
    }

    private fun getJson(url: String): JSONObject {
        val req = Request.Builder().url(url).get().build()
        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val obj = runCatching { JSONObject(raw) }.getOrNull()
            if (!resp.isSuccessful || obj == null) {
                throw IOException(obj?.optString("error") ?: "Kindle HTTP ${resp.code}")
            }
            return obj
        }
    }
}
