package com.gdrivestream.audio.data

import com.gdrivestream.audio.model.DriveCreds
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Base64

sealed class ParsedQrOrUrl {
    data class KindleLan(val baseUrl: String, val pin: String) : ParsedQrOrUrl()
    data class DirectCreds(val creds: DriveCreds) : ParsedQrOrUrl()
    data class ClientSecretOnly(
        val clientId: String,
        val clientSecret: String,
        val clientType: String = "installed", // "web" or "installed"
    ) : ParsedQrOrUrl()
}

object PairingParser {
    fun decodeBase64UrlToUtf8(input: String): String {
        var norm = input.trim().replace('-', '+').replace('_', '/')
        val pad = norm.length % 4
        if (pad != 0) {
            norm += "=".repeat(4 - pad)
        }
        val bytes = Base64.getDecoder().decode(norm)
        return String(bytes, StandardCharsets.UTF_8)
    }

    fun parseQrOrLink(rawInput: String): ParsedQrOrUrl? {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) return null

        // Raw JSON pasted directly
        if (trimmed.startsWith("{")) {
            return parseJsonString(trimmed)
        }

        // URL with #pair=... fragment or gdrivestream://pair#pair=...
        val pairMarker = "#pair="
        val hashIdx = trimmed.indexOf(pairMarker)
        if (hashIdx >= 0) {
            val encoded = trimmed.substring(hashIdx + pairMarker.length).substringBefore('&').trim()
            if (encoded.isNotBlank()) {
                val jsonStr = decodeBase64UrlToUtf8(encoded)
                val obj = JSONObject(jsonStr)
                val creds = DriveCreds.fromJson(obj)
                if (creds.hasValidAuth()) {
                    return ParsedQrOrUrl.DirectCreds(creds)
                }
            }
        }

        // Parse as URI for query params (pair=... or http://kindle-ip:8776/?pin=...)
        val normalizedUrl = if (trimmed.contains("://")) trimmed else "http://$trimmed"
        val uri = runCatching { URI(normalizedUrl) }.getOrNull() ?: return null
        val query = parseQueryParams(uri.rawQuery ?: "")
        val pairParam = query["pair"]
        if (!pairParam.isNullOrBlank()) {
            val jsonStr = decodeBase64UrlToUtf8(pairParam)
            val obj = JSONObject(jsonStr)
            val creds = DriveCreds.fromJson(obj)
            if (creds.hasValidAuth()) {
                return ParsedQrOrUrl.DirectCreds(creds)
            }
        }

        val pin = query["pin"].orEmpty().trim()
        val host = uri.host
        if (!host.isNullOrBlank() && pin.isNotBlank() && (uri.scheme == "http" || uri.scheme == "https")) {
            val portPart = if (uri.port > 0) ":${uri.port}" else ""
            val baseUrl = "${uri.scheme}://$host$portPart"
            return ParsedQrOrUrl.KindleLan(baseUrl = baseUrl, pin = pin)
        }
        return null
    }

    fun parseJsonString(jsonStr: String): ParsedQrOrUrl? {
        val obj = runCatching { JSONObject(jsonStr) }.getOrNull() ?: return null
        val creds = DriveCreds.fromJson(obj)
        if (creds.hasValidAuth()) {
            return ParsedQrOrUrl.DirectCreds(creds)
        }
        if (creds.clientId.isNotBlank()) {
            val clientType = if (obj.has("web") && !obj.has("installed")) "web" else "installed"
            return ParsedQrOrUrl.ClientSecretOnly(creds.clientId, creds.clientSecret, clientType)
        }
        return null
    }

    fun extractOAuthCode(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) return null
        if (!trimmed.contains("code=")) return trimmed
        val qIdx = trimmed.indexOf('?')
        val queryStr = if (qIdx >= 0) trimmed.substring(qIdx + 1) else trimmed
        return parseQueryParams(queryStr)["code"]?.takeIf { it.isNotBlank() }
    }

    fun parseRootFolderForProvider(provider: com.gdrivestream.audio.model.CloudProvider, input: String): String? {
        val s = input.trim()
        return when (provider) {
            com.gdrivestream.audio.model.CloudProvider.DROPBOX -> {
                if (s.isBlank() || s == "/" || s.equals("root", true) || s.equals("dropbox", true)) ""
                else {
                    Regex("dropbox\\.com/home(/[^?]+)").find(s)?.groupValues?.getOrNull(1)?.trimEnd('/')
                        ?: if (s.startsWith("id:")) s
                        else (if (s.startsWith("/")) s else "/$s").trimEnd('/')
                }
            }
            com.gdrivestream.audio.model.CloudProvider.ONEDRIVE -> {
                if (s.isBlank() || s.equals("root", true) || s.equals("onedrive", true) || s.equals("my files", true)) "root"
                else Regex("[?&](?:res)?id=([^&]+)").find(s)?.groupValues?.getOrNull(1)
                    ?: if (s.startsWith("http://", true) || s.startsWith("https://", true)) null else s
            }
            com.gdrivestream.audio.model.CloudProvider.WEBDAV -> {
                if (s.isBlank() || s == "/" || s.equals("root", true) || s.equals("webdav", true)) "/"
                else if (s.startsWith("http://", true) || s.startsWith("https://", true)) {
                    runCatching { URI(s).path?.ifBlank { "/" } }.getOrNull() ?: "/"
                } else {
                    val norm = if (s.startsWith("/")) s else "/$s"
                    if (norm.length > 1) norm.trimEnd('/') else norm
                }
            }
            com.gdrivestream.audio.model.CloudProvider.GDRIVE -> parseDriveFolderId(input)
        }
    }

    fun parseDriveFolderId(input: String): String? {
        val s = input.trim()
        if (s.isBlank() || s.equals("root", ignoreCase = true) || s.equals("my drive", ignoreCase = true)) {
            return "root"
        }
        Regex("/folders/([A-Za-z0-9_-]{10,})").find(s)?.groupValues?.getOrNull(1)?.let { return it }
        Regex("[?&]id=([A-Za-z0-9_-]{10,})").find(s)?.groupValues?.getOrNull(1)?.let { return it }
        if (Regex("^[A-Za-z0-9_-]{10,}$").matches(s)) return s
        return null
    }

    fun parseQueryParams(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        val map = linkedMapOf<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isBlank()) continue
            val eq = pair.indexOf('=')
            val k = if (eq >= 0) pair.substring(0, eq) else pair
            val v = if (eq >= 0) pair.substring(eq + 1) else ""
            val decK = runCatching { URLDecoder.decode(k, "UTF-8") }.getOrDefault(k)
            val decV = runCatching { URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
            if (decK.isNotBlank()) map[decK] = decV
        }
        return map
    }
}
