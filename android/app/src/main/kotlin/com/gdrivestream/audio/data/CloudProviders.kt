package com.gdrivestream.audio.data

import com.gdrivestream.audio.model.CloudProvider
import com.gdrivestream.audio.model.DriveCreds
import com.gdrivestream.audio.model.DriveItem
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.IOException
import java.io.StringReader
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import javax.xml.parsers.DocumentBuilderFactory

object CloudProviders {
    const val DROPBOX_API_BASE = "https://api.dropboxapi.com/2"
    const val DROPBOX_CONTENT_BASE = "https://content.dropboxapi.com/2"
    const val DROPBOX_TOKEN_URL = "https://api.dropboxapi.com/oauth2/token"
    const val DROPBOX_VIRTUAL_HOST = "dropbox-stream.gds.internal"

    const val ONEDRIVE_API_BASE = "https://graph.microsoft.com/v1.0"
    const val ONEDRIVE_TOKEN_URL = "https://login.microsoftonline.com/common/oauth2/v2.0/token"

    data class WebDavPreset(
        val id: String,
        val label: String,
        val exampleUrl: String,
        val defaultRoot: String,
        val note: String,
    )

    val WEBDAV_PRESETS = listOf(
        WebDavPreset(
            id = "nextcloud",
            label = "Nextcloud",
            exampleUrl = "https://cloud.example.com/remote.php/dav/files/USERNAME",
            defaultRoot = "/",
            note = "Use an App Password if 2FA is enabled.",
        ),
        WebDavPreset(
            id = "synology",
            label = "Synology",
            exampleUrl = "https://nas.local:5006",
            defaultRoot = "/",
            note = "Enable the WebDAV Server package on port 5006 (HTTPS) or 5005 (HTTP).",
        ),
        WebDavPreset(
            id = "koofr",
            label = "Koofr",
            exampleUrl = "https://app.koofr.net/dav/Koofr",
            defaultRoot = "/",
            note = "Generate a dedicated App Password under Koofr Preferences -> Password.",
        ),
        WebDavPreset(
            id = "pcloud",
            label = "pCloud",
            exampleUrl = "https://webdav.pcloud.com",
            defaultRoot = "/",
            note = "Use https://ewebdav.pcloud.com for EU-region pCloud accounts.",
        ),
        WebDavPreset(
            id = "custom",
            label = "Custom / rclone",
            exampleUrl = "https://host.example.com/dav",
            defaultRoot = "/",
            note = "Apple iCloud Drive has no third-party REST API; use Local Audio picker on phone or an rclone WebDAV bridge.",
        ),
    )

    private data class CachedTempLink(val url: String, val expiresAtSec: Long)
    private val dbxLinkCache = ConcurrentHashMap<String, CachedTempLink>()

    fun clearCachedLinks() {
        dbxLinkCache.clear()
    }

    fun buildConsentUrl(provider: CloudProvider, clientId: String, redirectUri: String, challenge: String): String {
        val enc = DriveApiClient::urlEncode
        return when (provider) {
            CloudProvider.DROPBOX -> "https://www.dropbox.com/oauth2/authorize?" +
                "client_id=${enc(clientId)}" +
                "&redirect_uri=${enc(redirectUri)}" +
                "&response_type=code" +
                "&token_access_type=offline" +
                "&code_challenge=${enc(challenge)}" +
                "&code_challenge_method=S256"

            CloudProvider.ONEDRIVE -> "https://login.microsoftonline.com/common/oauth2/v2.0/authorize?" +
                "client_id=${enc(clientId)}" +
                "&redirect_uri=${enc(redirectUri)}" +
                "&response_type=code" +
                "&scope=${enc("Files.Read Files.ReadWrite.AppFolder offline_access")}" +
                "&response_mode=query" +
                "&code_challenge=${enc(challenge)}" +
                "&code_challenge_method=S256"

            else -> DriveApiClient.buildOAuthConsentUrl(clientId, redirectUri, challenge)
        }
    }

    fun tokenEndpoint(provider: CloudProvider): String = when (provider) {
        CloudProvider.DROPBOX -> DROPBOX_TOKEN_URL
        CloudProvider.ONEDRIVE -> ONEDRIVE_TOKEN_URL
        else -> "https://oauth2.googleapis.com/token"
    }

    fun exchangeOAuthCode(
        http: OkHttpClient,
        provider: CloudProvider,
        clientId: String,
        clientSecret: String,
        code: String,
        codeVerifier: String,
        redirectUri: String,
    ): DriveCreds {
        val form = FormBody.Builder()
            .add("client_id", clientId)
            .add("code", code)
            .add("code_verifier", codeVerifier)
            .add("grant_type", "authorization_code")
            .add("redirect_uri", redirectUri)
            .apply {
                if (clientSecret.isNotBlank() && provider != CloudProvider.ONEDRIVE) {
                    add("client_secret", clientSecret)
                }
            }
            .build()
        val req = Request.Builder()
            .url(tokenEndpoint(provider))
            .post(form)
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val tok = runCatching { JSONObject(raw) }.getOrNull()
            val refresh = tok?.optString("refresh_token", "").orEmpty()
            if (!resp.isSuccessful || tok == null || refresh.isBlank()) {
                val msg = tok?.optString("error_description")?.ifBlank { tok.optString("error") }
                    ?: "${provider.displayName} token exchange failed (HTTP ${resp.code})"
                throw IOException(msg)
            }
            val now = System.currentTimeMillis() / 1000L
            return DriveCreds(
                provider = provider.id,
                authMode = "oauth",
                clientId = clientId,
                clientSecret = if (provider == CloudProvider.ONEDRIVE) "" else clientSecret,
                refreshToken = refresh,
                accessToken = tok.optString("access_token", ""),
                tokenExpiresAt = now + maxOf(60L, tok.optLong("expires_in", 3600L) - 60L),
                rootFolderId = provider.defaultRootId,
                rootFolderName = provider.defaultRootName,
                syncProgressToDrive = true,
            )
        }
    }

    /** Encodes a JSON object into HTTP-header-safe ASCII (escaping > 0x7F as \uXXXX) for Dropbox-API-Arg. */
    fun encodeDropboxApiArg(obj: JSONObject): String {
        val raw = obj.toString()
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            val code = ch.code
            if (code < 0x80) sb.append(ch)
            else sb.append(String.format("\\u%04x", code))
        }
        return sb.toString()
    }

    fun normalizeDropboxPath(fid: String): String {
        val s = fid.trim()
        if (s.isBlank() || s == "root" || s == "/") return ""
        if (s.startsWith("id:") || s.startsWith("rev:") || s.startsWith("ns:")) return s
        return (if (s.startsWith("/")) s else "/$s").trimEnd('/')
    }

    fun dropboxRpc(
        http: OkHttpClient,
        endpoint: String,
        payload: JSONObject,
        getToken: (forceRefresh: Boolean) -> String,
        baseUrl: String = DROPBOX_API_BASE,
    ): JSONObject {
        fun once(forceRefresh: Boolean): Pair<Int, String> {
            val tok = getToken(forceRefresh)
            val req = Request.Builder()
                .url("${baseUrl.trimEnd('/')}$endpoint")
                .header("Authorization", "Bearer $tok")
                .header("Accept", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=UTF-8".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                return resp.code to (resp.body?.string().orEmpty())
            }
        }
        var (code, text) = once(false)
        if (code == 401) {
            val retry = once(true)
            code = retry.first
            text = retry.second
        }
        if (code !in 200..299) {
            val summary = runCatching { JSONObject(text).optString("error_summary") }.getOrNull().orEmpty()
            throw IOException("Dropbox API $code: ${summary.ifBlank { text.take(180) }}")
        }
        return if (text.isBlank()) JSONObject() else JSONObject(text)
    }

    fun dropboxListFolder(
        http: OkHttpClient,
        folderId: String,
        searchQuery: String,
        getToken: (forceRefresh: Boolean) -> String,
    ): List<DriveItem> {
        val out = mutableListOf<DriveItem>()
        if (searchQuery.isNotBlank()) {
            val opts = JSONObject().put("max_results", 50)
            val np = normalizeDropboxPath(folderId)
            if (np.startsWith("/")) opts.put("path", np)
            val payload = JSONObject().put("query", searchQuery.trim()).put("options", opts)
            val res = dropboxRpc(http, "/files/search_v2", payload, getToken)
            val matches = res.optJSONArray("matches")
            if (matches != null) {
                for (i in 0 until matches.length()) {
                    val m = matches.optJSONObject(i) ?: continue
                    val metaWrap = m.optJSONObject("metadata") ?: continue
                    val raw = metaWrap.optJSONObject("metadata") ?: metaWrap
                    out.add(DriveItem.fromDropboxJson(raw))
                }
            }
        } else {
            val dbxPath = normalizeDropboxPath(folderId)
            var res = dropboxRpc(
                http,
                "/files/list_folder",
                JSONObject().put("path", dbxPath).put("include_deleted", false),
                getToken,
            )
            var pages = 0
            while (true) {
                pages++
                val arr = res.optJSONArray("entries")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { out.add(DriveItem.fromDropboxJson(it)) }
                    }
                }
                val hasMore = res.optBoolean("has_more", false)
                val cursor = res.optString("cursor", "")
                if (!hasMore || cursor.isBlank() || pages >= 5) break
                res = dropboxRpc(http, "/files/list_folder/continue", JSONObject().put("cursor", cursor), getToken)
            }
        }
        out.sortWith { a, b ->
            when {
                a.isFolder != b.isFolder -> if (a.isFolder) -1 else 1
                else -> NaturalSort.compare(a.name, b.name)
            }
        }
        return out
    }

    fun dropboxGetTempLinkBlocking(
        http: OkHttpClient,
        filePathOrId: String,
        forceRefresh: Boolean,
        getToken: (Boolean) -> String,
    ): String {
        val now = System.currentTimeMillis() / 1000L
        if (!forceRefresh) {
            val cached = dbxLinkCache[filePathOrId]
            if (cached != null && cached.expiresAtSec > now) {
                return cached.url
            }
        }
        val res = dropboxRpc(
            http,
            "/files/get_temporary_link",
            JSONObject().put("path", filePathOrId),
            getToken,
        )
        val link = res.optString("link", "")
        if (link.isBlank()) throw IOException("Dropbox did not return a download link.")
        dbxLinkCache[filePathOrId] = CachedTempLink(link, now + 10800L)
        return link
    }

    fun dropboxReadSyncJson(
        http: OkHttpClient,
        filename: String,
        getToken: (Boolean) -> String,
    ): JSONObject? {
        val argHeader = encodeDropboxApiArg(JSONObject().put("path", "/.gdrivestream_sync/$filename"))
        fun once(forceRefresh: Boolean): Pair<Int, String> {
            val tok = getToken(forceRefresh)
            val req = Request.Builder()
                .url("$DROPBOX_CONTENT_BASE/files/download")
                .header("Authorization", "Bearer $tok")
                .header("Dropbox-API-Arg", argHeader)
                .post("".toRequestBody())
                .build()
            http.newCall(req).execute().use { resp ->
                return resp.code to (resp.body?.string().orEmpty())
            }
        }
        var (code, text) = once(false)
        if (code == 401) {
            val retry = once(true)
            code = retry.first
            text = retry.second
        }
        if (code == 409) return null
        if (code !in 200..299) throw IOException("Dropbox sync read $code: ${text.take(160)}")
        return if (text.isBlank()) null else runCatching { JSONObject(text) }.getOrNull()
    }

    fun dropboxWriteSyncJson(
        http: OkHttpClient,
        filename: String,
        payload: JSONObject,
        getToken: (Boolean) -> String,
    ): Boolean {
        val argHeader = encodeDropboxApiArg(
            JSONObject()
                .put("path", "/.gdrivestream_sync/$filename")
                .put("mode", "overwrite")
                .put("mute", true)
        )
        val bodyBytes = payload.toString().toRequestBody("application/octet-stream".toMediaType())
        fun once(forceRefresh: Boolean): Pair<Int, String> {
            val tok = getToken(forceRefresh)
            val req = Request.Builder()
                .url("$DROPBOX_CONTENT_BASE/files/upload")
                .header("Authorization", "Bearer $tok")
                .header("Dropbox-API-Arg", argHeader)
                .post(bodyBytes)
                .build()
            http.newCall(req).execute().use { resp ->
                return resp.code to (resp.body?.string().orEmpty())
            }
        }
        var (code, text) = once(false)
        if (code == 401) {
            val retry = once(true)
            code = retry.first
            text = retry.second
        }
        if (code !in 200..299) throw IOException("Dropbox sync write $code: ${text.take(160)}")
        return true
    }

    fun oneDriveListFolder(
        http: OkHttpClient,
        folderId: String,
        searchQuery: String,
        creds: DriveCreds,
        getToken: (Boolean) -> String,
    ): List<DriveItem> {
        val out = mutableListOf<DriveItem>()
        var nextUrl: String? = if (searchQuery.isNotBlank()) {
            val escaped = searchQuery.trim().replace("'", "''")
            val fid = folderId.ifBlank { creds.rootFolderId }.ifBlank { "root" }
            if (fid == "root") {
                "$ONEDRIVE_API_BASE/me/drive/root/search(q='${DriveApiClient.urlEncode(escaped)}')?\$top=50&\$select=id,name,size,file,folder,remoteItem"
            } else {
                "$ONEDRIVE_API_BASE/me/drive/items/${DriveApiClient.urlEncode(fid)}/search(q='${DriveApiClient.urlEncode(escaped)}')?\$top=50&\$select=id,name,size,file,folder,remoteItem"
            }
        } else {
            val fid = folderId.ifBlank { creds.rootFolderId }.ifBlank { "root" }
            val base = if (fid == "root") "$ONEDRIVE_API_BASE/me/drive/root/children"
            else "$ONEDRIVE_API_BASE/me/drive/items/${DriveApiClient.urlEncode(fid)}/children"
            "$base?\$top=200&\$select=id,name,size,file,folder,remoteItem"
        }

        var pages = 0
        while (!nextUrl.isNullOrBlank() && pages < 5) {
            pages++
            val urlToFetch = nextUrl
            fun once(forceRefresh: Boolean): Pair<Int, String> {
                val tok = getToken(forceRefresh)
                val req = Request.Builder()
                    .url(urlToFetch)
                    .header("Authorization", "Bearer $tok")
                    .header("Accept", "application/json")
                    .get()
                    .build()
                http.newCall(req).execute().use { resp ->
                    return resp.code to (resp.body?.string().orEmpty())
                }
            }
            var (code, text) = once(false)
            if (code == 401) {
                val retry = once(true)
                code = retry.first
                text = retry.second
            }
            if (code !in 200..299) {
                throw IOException("OneDrive API $code: ${text.take(180)}")
            }
            val obj = JSONObject(text)
            val arr = obj.optJSONArray("value")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { out.add(DriveItem.fromOneDriveJson(it)) }
                }
            }
            nextUrl = obj.optString("@odata.nextLink", "").ifBlank { null }
        }

        out.sortWith { a, b ->
            when {
                a.isFolder != b.isFolder -> if (a.isFolder) -1 else 1
                else -> NaturalSort.compare(a.name, b.name)
            }
        }
        return out
    }

    fun oneDriveReadSyncJson(
        http: OkHttpClient,
        filename: String,
        getToken: (Boolean) -> String,
    ): JSONObject? {
        val url = "$ONEDRIVE_API_BASE/me/drive/special/approot:/gdrivestream/${DriveApiClient.urlEncode(filename)}:/content"
        fun once(forceRefresh: Boolean): Pair<Int, String> {
            val tok = getToken(forceRefresh)
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $tok")
                .header("Accept", "application/json")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                return resp.code to (resp.body?.string().orEmpty())
            }
        }
        var (code, text) = once(false)
        if (code == 401) {
            val retry = once(true)
            code = retry.first
            text = retry.second
        }
        if (code == 404) return null
        if (code !in 200..299) throw IOException("OneDrive sync read $code: ${text.take(160)}")
        return if (text.isBlank()) null else runCatching { JSONObject(text) }.getOrNull()
    }

    fun oneDriveWriteSyncJson(
        http: OkHttpClient,
        filename: String,
        payload: JSONObject,
        getToken: (Boolean) -> String,
    ): Boolean {
        val url = "$ONEDRIVE_API_BASE/me/drive/special/approot:/gdrivestream/${DriveApiClient.urlEncode(filename)}:/content"
        val body = payload.toString().toRequestBody("application/json; charset=UTF-8".toMediaType())
        fun once(forceRefresh: Boolean): Pair<Int, String> {
            val tok = getToken(forceRefresh)
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $tok")
                .put(body)
                .build()
            http.newCall(req).execute().use { resp ->
                return resp.code to (resp.body?.string().orEmpty())
            }
        }
        var (code, text) = once(false)
        if (code == 401) {
            val retry = once(true)
            code = retry.first
            text = retry.second
        }
        if (code !in 200..299) throw IOException("OneDrive sync write $code: ${text.take(160)}")
        return true
    }

    // -------------------- WebDAV --------------------

    private const val PROPFIND_XML = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
        "<d:propfind xmlns:d=\"DAV:\">" +
        "<d:prop><d:displayname/><d:getcontentlength/><d:getcontenttype/><d:resourcetype/></d:prop>" +
        "</d:propfind>"

    fun webdavAuthHeader(creds: DriveCreds): String? {
        if (creds.webdavUsername.isBlank() && creds.webdavPassword.isBlank()) return null
        return Credentials.basic(creds.webdavUsername, creds.webdavPassword, StandardCharsets.UTF_8)
    }

    private fun encodeUrlPath(rawPath: String): String {
        val p = rawPath.ifBlank { "/" }
        if (p == "/") return "/"
        val trailing = p.endsWith("/")
        val joined = p.split('/').filter { it.isNotEmpty() }
            .joinToString("/") { DriveApiClient.urlEncode(it) }
        return "/" + joined + (if (trailing && joined.isNotEmpty()) "/" else "")
    }

    private fun normalizeComparePath(href: String): String {
        val withoutOrigin = if (href.startsWith("http://", true) || href.startsWith("https://", true)) {
            runCatching { URI(href).rawPath }.getOrNull().orEmpty()
        } else href
        val decoded = runCatching { URLDecoder.decode(withoutOrigin, "UTF-8") }.getOrDefault(withoutOrigin)
        val trimmed = decoded.trimEnd('/')
        return trimmed.ifBlank { "/" }
    }

    data class WebDavTarget(val url: String, val normalizedFullPath: String, val basePathPrefix: String)

    fun webdavResolveTarget(baseUrl: String, pathOrId: String, isDir: Boolean): WebDavTarget {
        val cleanBase = DriveCreds.normalizeWebDavUrl(baseUrl)
        if (cleanBase.isBlank()) throw IOException("WebDAV URL is missing.")
        val uri = URI(cleanBase)
        val portPart = if (uri.port > 0) ":${uri.port}" else ""
        val origin = "${uri.scheme}://${uri.host}$portPart"
        val basePath = (uri.path ?: "").trimEnd('/')
        val rel = when (val t = pathOrId.trim()) {
            "", "root", "/" -> ""
            else -> if (t.startsWith("/")) t else "/$t"
        }
        val fullRaw = (basePath + rel).ifBlank { "/" }
        var encoded = encodeUrlPath(fullRaw)
        if (isDir && !encoded.endsWith("/")) encoded += "/"
        else if (!isDir && encoded.length > 1) encoded = encoded.trimEnd('/')
        return WebDavTarget(
            url = "$origin$encoded",
            normalizedFullPath = normalizeComparePath(fullRaw),
            basePathPrefix = basePath,
        )
    }

    fun parseWebDavPropfind(
        xml: String,
        basePathPrefix: String,
        requestedNormPath: String?,
        excludeSelf: Boolean = true,
    ): List<DriveItem> {
        val dbf = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        }
        val doc = dbf.newDocumentBuilder().parse(InputSource(StringReader(xml)))
        val responses = doc.getElementsByTagNameNS("*", "response")
        val normBase = normalizeComparePath(basePathPrefix).let { if (it == "/") "" else it }
        val out = mutableListOf<DriveItem>()

        for (i in 0 until responses.length) {
            val node = responses.item(i) as? Element ?: continue
            val hrefEl = node.getElementsByTagNameNS("*", "href").item(0)
            val rawHref = hrefEl?.textContent?.trim().orEmpty()
            val normHref = normalizeComparePath(rawHref)
            val isSelf = requestedNormPath != null && normHref == requestedNormPath
            if (excludeSelf && isSelf) continue

            val resTypes = node.getElementsByTagNameNS("*", "collection")
            val isFolder = resTypes.length > 0 || rawHref.endsWith("/")

            val dispName = node.getElementsByTagNameNS("*", "displayname").item(0)?.textContent?.trim().orEmpty()
            val fallbackSeg = normHref.substringAfterLast('/')
            val name = dispName.ifBlank { fallbackSeg.ifBlank { "WebDAV" } }
            if (name == ".gdrivestream_sync") continue

            val clenStr = node.getElementsByTagNameNS("*", "getcontentlength").item(0)?.textContent?.trim().orEmpty()
            val size = clenStr.toLongOrNull() ?: 0L
            val mime = node.getElementsByTagNameNS("*", "getcontenttype").item(0)?.textContent?.trim().orEmpty()

            var relId = normHref
            if (normBase.isNotEmpty() && relId.startsWith(normBase)) {
                val rest = relId.substring(normBase.length)
                relId = if (rest.isEmpty()) "/" else if (rest.startsWith("/")) rest else "/$rest"
            }

            val ext = DriveItem.extractExt(name, isFolder)
            val isAudio = !isFolder && (DriveItem.AUDIO_EXTS.contains(ext) || mime.startsWith("audio/", true))
            out.add(
                DriveItem(
                    id = relId,
                    name = name,
                    ext = ext,
                    size = size,
                    mimeType = if (isFolder) "application/vnd.folder" else mime,
                    isFolder = isFolder,
                    isAudio = isAudio,
                )
            )
        }
        return out
    }

    fun webdavListFolder(
        http: OkHttpClient,
        creds: DriveCreds,
        folderId: String,
        searchQuery: String,
    ): List<DriveItem> {
        fun listDir(fid: String): List<DriveItem> {
            val target = webdavResolveTarget(creds.webdavUrl, fid, isDir = true)
            val req = Request.Builder()
                .url(target.url)
                .method("PROPFIND", PROPFIND_XML.toRequestBody("application/xml; charset=utf-8".toMediaType()))
                .header("Depth", "1")
                .apply { webdavAuthHeader(creds)?.let { header("Authorization", it) } }
                .build()
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (resp.code != 207 && resp.code !in 200..299) {
                    throw IOException("WebDAV HTTP ${resp.code}: ${raw.take(160)}")
                }
                return parseWebDavPropfind(raw, target.basePathPrefix, target.normalizedFullPath, excludeSelf = true)
            }
        }

        val out = if (searchQuery.isNotBlank()) {
            val q = searchQuery.trim().lowercase()
            val start = folderId.ifBlank { creds.rootFolderId }.ifBlank { "/" }
            val queue = ArrayDeque<String>().apply { add(start) }
            val visited = hashSetOf(start)
            val hits = mutableListOf<DriveItem>()
            var scanned = 0
            while (queue.isNotEmpty() && scanned < 25) {
                val cur = queue.removeFirst()
                scanned++
                val items = listDir(cur)
                for (it in items) {
                    if (it.name.lowercase().contains(q)) hits.add(it)
                    if (it.isFolder && !visited.contains(it.id) && (scanned + queue.size) < 25) {
                        visited.add(it.id)
                        queue.addLast(it.id)
                    }
                }
            }
            hits
        } else {
            listDir(folderId.ifBlank { creds.rootFolderId }.ifBlank { "/" })
        }

        return out.sortedWith { a, b ->
            when {
                a.isFolder != b.isFolder -> if (a.isFolder) -1 else 1
                else -> NaturalSort.compare(a.name, b.name)
            }
        }
    }

    fun webdavReadSyncJson(http: OkHttpClient, creds: DriveCreds, filename: String): JSONObject? {
        val target = webdavResolveTarget(creds.webdavUrl, "/.gdrivestream_sync/$filename", isDir = false)
        val req = Request.Builder()
            .url(target.url)
            .apply { webdavAuthHeader(creds)?.let { header("Authorization", it) } }
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            if (resp.code == 404) return null
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("WebDAV sync read ${resp.code}: ${raw.take(140)}")
            return if (raw.isBlank()) null else runCatching { JSONObject(raw) }.getOrNull()
        }
    }

    fun webdavWriteSyncJson(http: OkHttpClient, creds: DriveCreds, filename: String, payload: JSONObject): Boolean {
        val dirTarget = webdavResolveTarget(creds.webdavUrl, "/.gdrivestream_sync", isDir = true)
        val mkReq = Request.Builder()
            .url(dirTarget.url)
            .method("MKCOL", ByteArray(0).toRequestBody(null))
            .apply { webdavAuthHeader(creds)?.let { header("Authorization", it) } }
            .build()
        runCatching { http.newCall(mkReq).execute().close() }

        val target = webdavResolveTarget(creds.webdavUrl, "/.gdrivestream_sync/$filename", isDir = false)
        val putReq = Request.Builder()
            .url(target.url)
            .apply { webdavAuthHeader(creds)?.let { header("Authorization", it) } }
            .put(payload.toString().toRequestBody("application/json; charset=UTF-8".toMediaType()))
            .build()
        http.newCall(putReq).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("WebDAV sync write ${resp.code}")
            return true
        }
    }
}
