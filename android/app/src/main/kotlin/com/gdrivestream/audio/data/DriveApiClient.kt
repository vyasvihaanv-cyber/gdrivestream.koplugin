package com.gdrivestream.audio.data

import com.gdrivestream.audio.model.CloudProvider
import com.gdrivestream.audio.model.DriveCreds
import com.gdrivestream.audio.model.DriveItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

class DriveApiClient(
    private val http: OkHttpClient = defaultHttpClient(),
    private val getCreds: () -> DriveCreds?,
    private val updateCreds: (DriveCreds) -> Unit,
) {
    private val tokenLock = Any()

    fun buildStreamUrl(fileId: String, creds: DriveCreds?): String {
        val cp = creds?.cloudProvider() ?: CloudProvider.GDRIVE
        return when (cp) {
            CloudProvider.DROPBOX -> "https://${CloudProviders.DROPBOX_VIRTUAL_HOST}/stream?path=${urlEncode(fileId)}"
            CloudProvider.ONEDRIVE -> "${CloudProviders.ONEDRIVE_API_BASE}/me/drive/items/${urlEncode(fileId)}/content"
            CloudProvider.WEBDAV -> {
                val base = creds?.webdavUrl.orEmpty()
                if (base.isBlank()) fileId
                else CloudProviders.webdavResolveTarget(base, fileId, isDir = false).url
            }
            CloudProvider.GDRIVE -> {
                val base = "https://www.googleapis.com/drive/v3/files/${urlEncode(fileId)}?alt=media&supportsAllDrives=true"
                if (creds?.authMode == "api_key") "$base&key=${urlEncode(creds.apiKey)}" else base
            }
        }
    }

    fun getValidAccessTokenBlocking(forceRefresh: Boolean = false): String {
        synchronized(tokenLock) {
            val c = getCreds() ?: throw IOException("No cloud storage account is connected.")
            val cp = c.cloudProvider()
            if (cp == CloudProvider.WEBDAV || c.authMode == "webdav" || c.authMode == "api_key") return ""
            val now = System.currentTimeMillis() / 1000L
            if (!forceRefresh && c.accessToken.isNotBlank() && (c.tokenExpiresAt == 0L || now < c.tokenExpiresAt - 30L)) {
                return c.accessToken
            }
            if ((c.clientId.isBlank() && c.tokenProxyUrl.isBlank()) || c.refreshToken.isBlank()) {
                throw IOException("Missing ${cp.displayName} OAuth refresh token.")
            }
            val proxyUrl = DriveCreds.normalizeProxyUrl(c.tokenProxyUrl)
            val req = if (cp == CloudProvider.GDRIVE && proxyUrl.isNotBlank()) {
                val payload = JSONObject().apply {
                    put("action", "refresh")
                    put("refresh_token", c.refreshToken)
                    if (c.clientId.isNotBlank()) put("client_id", c.clientId)
                }
                Request.Builder()
                    .url(proxyUrl)
                    .post(payload.toString().toRequestBody("application/json; charset=UTF-8".toMediaType()))
                    .build()
            } else {
                val form = FormBody.Builder()
                    .add("client_id", c.clientId)
                    .add("refresh_token", c.refreshToken)
                    .add("grant_type", "refresh_token")
                    .apply {
                        if (c.clientSecret.isNotBlank() && cp != CloudProvider.ONEDRIVE) add("client_secret", c.clientSecret)
                    }
                    .build()
                Request.Builder()
                    .url(CloudProviders.tokenEndpoint(cp))
                    .header("Accept", "application/json")
                    .post(form)
                    .build()
            }
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(raw) }.getOrNull()
                if (!resp.isSuccessful || json == null || json.optString("access_token").isBlank()) {
                    val msg = json?.optString("error_description")?.ifBlank { json.optString("error") }
                        ?: "OAuth refresh failed (HTTP ${resp.code})"
                    throw IOException(msg)
                }
                val newToken = json.getString("access_token")
                val expiresIn = json.optLong("expires_in", 3600L)
                val returnedCid = json.optString("client_id", "").trim().ifBlank { c.clientId }
                val newRt = json.optString("refresh_token", "").trim().ifBlank { c.refreshToken }
                val updated = c.copy(
                    clientId = returnedCid,
                    refreshToken = newRt,
                    accessToken = newToken,
                    tokenExpiresAt = now + maxOf(60L, expiresIn - 60L),
                )
                updateCreds(updated)
                return newToken
            }
        }
    }

    suspend fun listFolder(folderId: String, searchQuery: String = ""): List<DriveItem> =
        withContext(Dispatchers.IO) {
            val creds = getCreds() ?: throw IOException("No cloud storage account is connected.")
            when (creds.cloudProvider()) {
                CloudProvider.DROPBOX -> return@withContext CloudProviders.dropboxListFolder(
                    http = http,
                    folderId = folderId.ifBlank { creds.rootFolderId },
                    searchQuery = searchQuery,
                    getToken = { force -> getValidAccessTokenBlocking(force) },
                )
                CloudProvider.ONEDRIVE -> return@withContext CloudProviders.oneDriveListFolder(
                    http = http,
                    folderId = folderId.ifBlank { creds.rootFolderId },
                    searchQuery = searchQuery,
                    creds = creds,
                    getToken = { force -> getValidAccessTokenBlocking(force) },
                )
                CloudProvider.WEBDAV -> return@withContext CloudProviders.webdavListFolder(
                    http = http,
                    creds = creds,
                    folderId = folderId.ifBlank { creds.rootFolderId },
                    searchQuery = searchQuery,
                )
                CloudProvider.GDRIVE -> Unit
            }

            val q = if (searchQuery.isNotBlank()) {
                val safe = searchQuery.replace("'", "\\'")
                "name contains '$safe' and trashed = false"
            } else {
                val safeId = (folderId.ifBlank { creds.rootFolderId }).replace("'", "\\'")
                "'$safeId' in parents and trashed = false"
            }
            val all = mutableListOf<DriveItem>()
            var pageToken: String? = null
            var pages = 0
            do {
                pages++
                val sb = StringBuilder(
                    "https://www.googleapis.com/drive/v3/files?supportsAllDrives=true&includeItemsFromAllDrives=true&pageSize=200"
                )
                sb.append("&fields=").append(urlEncode("nextPageToken,files(id,name,mimeType,size)"))
                sb.append("&q=").append(urlEncode(q))
                if (!pageToken.isNullOrBlank()) {
                    sb.append("&pageToken=").append(urlEncode(pageToken))
                }
                val json = executeDriveJson(sb.toString())
                val arr = json.optJSONArray("files")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { all.add(DriveItem.fromRawDriveJson(it)) }
                    }
                }
                pageToken = json.optString("nextPageToken", "").ifBlank { null }
            } while (pageToken != null && pages < 5)

            all.sortWith { a, b ->
                when {
                    a.isFolder != b.isFolder -> if (a.isFolder) -1 else 1
                    else -> NaturalSort.compare(a.name, b.name)
                }
            }
            all
        }

    suspend fun listAudioInFolder(folderId: String): List<DriveItem> =
        listFolder(folderId).filter { it.isAudio }.sortedWith { a, b -> NaturalSort.compare(a.name, b.name) }

    suspend fun findCoverImageInFolder(folderId: String): DriveItem? = runCatching {
        val items = listFolder(folderId).filter { !it.isFolder && !it.isAudio }
        val images = items.filter { item ->
            val ext = item.ext.lowercase()
            val mime = item.mimeType.lowercase()
            (ext in setOf("jpg", "jpeg", "png", "webp") || mime.startsWith("image/")) &&
                (item.size <= 0L || item.size <= 8L * 1024L * 1024L)
        }
        val preferredNames = listOf("cover", "folder", "front", "artwork", "albumart", "thumb")
        for (pref in preferredNames) {
            images.firstOrNull {
                val base = it.name.substringBeforeLast('.').lowercase().trim()
                base == pref || base.startsWith("$pref.") || base.startsWith("$pref ")
            }?.let { return@runCatching it }
        }
        images.firstOrNull()
    }.getOrNull()

    suspend fun readAppDataJson(filename: String): JSONObject? = withContext(Dispatchers.IO) {
        val creds = getCreds() ?: return@withContext null
        when (creds.cloudProvider()) {
            CloudProvider.WEBDAV -> return@withContext CloudProviders.webdavReadSyncJson(http, creds, filename)
            CloudProvider.DROPBOX -> {
                if (creds.authMode != "oauth") return@withContext null
                return@withContext CloudProviders.dropboxReadSyncJson(http, filename) { f -> getValidAccessTokenBlocking(f) }
            }
            CloudProvider.ONEDRIVE -> {
                if (creds.authMode != "oauth") return@withContext null
                return@withContext CloudProviders.oneDriveReadSyncJson(http, filename) { f -> getValidAccessTokenBlocking(f) }
            }
            CloudProvider.GDRIVE -> if (creds.authMode != "oauth") return@withContext null
        }
        val q = "name = '${filename.replace("'", "\\'")}' and 'appDataFolder' in parents and trashed = false"
        val listUrl = "https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&pageSize=1&fields=files(id,name)&q=${urlEncode(q)}"
        val list = executeDriveJson(listUrl)
        val fileObj = list.optJSONArray("files")?.optJSONObject(0) ?: return@withContext null
        val fileId = fileObj.optString("id", "").ifBlank { return@withContext null }
        executeDriveJson("https://www.googleapis.com/drive/v3/files/${urlEncode(fileId)}?alt=media")
    }

    suspend fun writeAppDataJson(filename: String, payload: JSONObject): Boolean = withContext(Dispatchers.IO) {
        val creds = getCreds() ?: return@withContext false
        when (creds.cloudProvider()) {
            CloudProvider.WEBDAV -> return@withContext CloudProviders.webdavWriteSyncJson(http, creds, filename, payload)
            CloudProvider.DROPBOX -> {
                if (creds.authMode != "oauth") return@withContext false
                return@withContext CloudProviders.dropboxWriteSyncJson(http, filename, payload) { f -> getValidAccessTokenBlocking(f) }
            }
            CloudProvider.ONEDRIVE -> {
                if (creds.authMode != "oauth") return@withContext false
                return@withContext CloudProviders.oneDriveWriteSyncJson(http, filename, payload) { f -> getValidAccessTokenBlocking(f) }
            }
            CloudProvider.GDRIVE -> if (creds.authMode != "oauth") return@withContext false
        }
        val bodyStr = payload.toString()
        val q = "name = '${filename.replace("'", "\\'")}' and 'appDataFolder' in parents and trashed = false"
        val listUrl = "https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&pageSize=1&fields=files(id)&q=${urlEncode(q)}"
        val list = executeDriveJson(listUrl)
        val existingId = list.optJSONArray("files")?.optJSONObject(0)?.optString("id", "")?.ifBlank { null }
        val jsonMediaType = "application/json; charset=UTF-8".toMediaType()
        if (existingId != null) {
            executeDriveRequest(
                url = "https://www.googleapis.com/upload/drive/v3/files/${urlEncode(existingId)}?uploadType=media",
                method = "PATCH",
                body = bodyStr.toRequestBody(jsonMediaType),
            )
            return@withContext true
        }
        val boundary = "gds_${System.currentTimeMillis()}"
        val meta = JSONObject().apply {
            put("name", filename)
            put("parents", org.json.JSONArray().put("appDataFolder"))
        }.toString()
        val multipart = buildString {
            append("--").append(boundary).append("\r\n")
            append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            append(meta).append("\r\n")
            append("--").append(boundary).append("\r\n")
            append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            append(bodyStr).append("\r\n")
            append("--").append(boundary).append("--")
        }
        executeDriveRequest(
            url = "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart",
            method = "POST",
            body = multipart.toRequestBody("multipart/related; boundary=$boundary".toMediaType()),
        )
        true
    }

    suspend fun exchangeOAuthCode(
        clientId: String,
        clientSecret: String,
        code: String,
        codeVerifier: String,
        redirectUri: String,
        provider: CloudProvider = CloudProvider.GDRIVE,
    ): DriveCreds = withContext(Dispatchers.IO) {
        if (provider != CloudProvider.GDRIVE) {
            return@withContext CloudProviders.exchangeOAuthCode(
                http = http,
                provider = provider,
                clientId = clientId,
                clientSecret = clientSecret,
                code = code,
                codeVerifier = codeVerifier,
                redirectUri = redirectUri,
            )
        }
        val form = FormBody.Builder()
            .add("client_id", clientId)
            .add("code", code)
            .add("code_verifier", codeVerifier)
            .add("grant_type", "authorization_code")
            .add("redirect_uri", redirectUri)
            .apply {
                if (clientSecret.isNotBlank()) add("client_secret", clientSecret)
            }
            .build()
        val req = Request.Builder()
            .url("https://oauth2.googleapis.com/token")
            .post(form)
            .build()
        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val tok = runCatching { JSONObject(raw) }.getOrNull()
            val refresh = tok?.optString("refresh_token", "").orEmpty()
            if (!resp.isSuccessful || tok == null || refresh.isBlank()) {
                val msg = tok?.optString("error_description")?.ifBlank { tok.optString("error") }
                    ?: "Token exchange failed (HTTP ${resp.code})"
                throw IOException(msg)
            }
            val now = System.currentTimeMillis() / 1000L
            DriveCreds(
                provider = CloudProvider.GDRIVE.id,
                authMode = "oauth",
                clientId = clientId,
                clientSecret = clientSecret,
                refreshToken = refresh,
                accessToken = tok.optString("access_token", ""),
                tokenExpiresAt = now + maxOf(60L, tok.optLong("expires_in", 3600L) - 60L),
                rootFolderId = "root",
                rootFolderName = "My Drive",
                syncProgressToDrive = true,
            )
        }
    }

    /** Exchanges the one-time serverAuthCode returned by Play Services AuthorizationClient for a permanent refresh_token. */
    suspend fun exchangeServerAuthCode(
        webClientId: String,
        webClientSecret: String,
        serverAuthCode: String,
        tokenProxyUrl: String = "",
    ): DriveCreds = withContext(Dispatchers.IO) {
        val normalizedProxy = DriveCreds.normalizeProxyUrl(tokenProxyUrl)
        val useProxy = normalizedProxy.isNotBlank() && webClientSecret.isBlank()
        val req = if (useProxy) {
            val payload = JSONObject().apply {
                put("action", "exchange")
                put("code", serverAuthCode)
                if (webClientId.isNotBlank()) put("client_id", webClientId)
            }
            Request.Builder()
                .url(normalizedProxy)
                .post(payload.toString().toRequestBody("application/json; charset=UTF-8".toMediaType()))
                .build()
        } else {
            val form = FormBody.Builder()
                .add("client_id", webClientId)
                .add("code", serverAuthCode)
                .add("grant_type", "authorization_code")
                .apply {
                    if (webClientSecret.isNotBlank()) add("client_secret", webClientSecret)
                }
                .build()
            Request.Builder()
                .url("https://oauth2.googleapis.com/token")
                .post(form)
                .build()
        }
        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val tok = runCatching { JSONObject(raw) }.getOrNull()
            val refresh = tok?.optString("refresh_token", "").orEmpty()
            val access = tok?.optString("access_token", "").orEmpty()
            if (!resp.isSuccessful || tok == null || (refresh.isBlank() && access.isBlank())) {
                val msg = tok?.optString("error_description")?.ifBlank { tok.optString("error") }
                    ?: "Google serverAuthCode exchange failed (HTTP ${resp.code})"
                throw IOException(msg)
            }
            if (refresh.isBlank()) {
                throw IOException("Google did not return a refresh_token. Try signing in again or check your OAuth broker / Web Client Secret.")
            }
            val now = System.currentTimeMillis() / 1000L
            val resolvedCid = tok.optString("client_id", "").trim().ifBlank { webClientId }
            DriveCreds(
                authMode = "oauth",
                clientId = resolvedCid,
                clientSecret = if (useProxy) "" else webClientSecret,
                tokenProxyUrl = if (useProxy) normalizedProxy else "",
                refreshToken = refresh,
                accessToken = access,
                tokenExpiresAt = now + maxOf(60L, tok.optLong("expires_in", 3600L) - 60L),
                rootFolderId = "root",
                rootFolderName = "My Drive",
                syncProgressToDrive = true,
            )
        }
    }

    private fun executeDriveJson(url: String): JSONObject {
        val text = executeDriveRequest(url, method = "GET", body = null)
        return if (text.isBlank()) JSONObject() else JSONObject(text)
    }

    private fun executeDriveRequest(url: String, method: String, body: okhttp3.RequestBody?): String {
        val creds = getCreds() ?: throw IOException("Not connected to Google Drive.")
        fun runOnce(forceRefresh: Boolean): Pair<Int, String> {
            val reqBuilder = Request.Builder().header("Accept", "application/json")
            val finalUrl = if (creds.authMode == "api_key") {
                val sep = if (url.contains('?')) '&' else '?'
                "$url${sep}key=${urlEncode(creds.apiKey)}"
            } else {
                val tok = getValidAccessTokenBlocking(forceRefresh)
                reqBuilder.header("Authorization", "Bearer $tok")
                url
            }
            reqBuilder.url(finalUrl)
            when (method) {
                "POST" -> reqBuilder.post(body ?: "".toRequestBody())
                "PATCH" -> reqBuilder.patch(body ?: "".toRequestBody())
                else -> reqBuilder.get()
            }
            http.newCall(reqBuilder.build()).execute().use { resp ->
                return resp.code to (resp.body?.string().orEmpty())
            }
        }
        var (code, text) = runOnce(false)
        if (code == 401 && creds.authMode != "api_key") {
            val retry = runOnce(true)
            code = retry.first
            text = retry.second
        }
        if (code !in 200..299) {
            throw IOException("Drive API $code: ${text.take(180)}")
        }
        return text
    }

    companion object {
        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        fun urlEncode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

        fun generatePkceVerifier(): String {
            val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
            val rng = SecureRandom()
            return buildString(64) {
                repeat(64) { append(chars[rng.nextInt(chars.length)]) }
            }
        }

        fun pkceChallengeS256(verifier: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        }

        fun buildOAuthConsentUrl(clientId: String, redirectUri: String, challenge: String): String {
            val scope = "https://www.googleapis.com/auth/drive.readonly https://www.googleapis.com/auth/drive.appdata"
            return "https://accounts.google.com/o/oauth2/v2/auth?" +
                "client_id=${urlEncode(clientId)}" +
                "&redirect_uri=${urlEncode(redirectUri)}" +
                "&response_type=code" +
                "&scope=${urlEncode(scope)}" +
                "&access_type=offline" +
                "&prompt=consent" +
                "&code_challenge=${urlEncode(challenge)}" +
                "&code_challenge_method=S256"
        }
    }
}
