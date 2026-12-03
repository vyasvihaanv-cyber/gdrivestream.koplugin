package com.gdrivestream.audio.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class PairingParserTest {
    @Test
    fun parsesKindleLanUrl() {
        val res = PairingParser.parseQrOrLink("http://192.168.1.42:8776/?pin=654321")
        assertTrue(res is ParsedQrOrUrl.KindleLan)
        val lan = res as ParsedQrOrUrl.KindleLan
        assertEquals("http://192.168.1.42:8776", lan.baseUrl)
        assertEquals("654321", lan.pin)
    }

    @Test
    fun parsesHostedPwaHashPairPayload() {
        val payload = JSONObject().apply {
            put("v", 1)
            put("auth_mode", "oauth")
            put("client_id", "cid-123.apps.googleusercontent.com")
            put("refresh_token", "1//refresh-xyz")
            put("root_folder_id", "folder-root")
            put("audio_folder_id", "folder-audio")
            put("audio_folder_name", "Audiobooks")
            put("sync_progress_to_drive", true)
        }
        val b64 = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(payload.toString().toByteArray(StandardCharsets.UTF_8))
        val url = "https://vyasvihaanv-cyber.github.io/gdrivestream.koplugin/#pair=$b64"
        val res = PairingParser.parseQrOrLink(url)
        assertTrue(res is ParsedQrOrUrl.DirectCreds)
        val creds = (res as ParsedQrOrUrl.DirectCreds).creds
        assertEquals("cid-123.apps.googleusercontent.com", creds.clientId)
        assertEquals("1//refresh-xyz", creds.refreshToken)
        assertEquals("folder-audio", creds.audioFolderId)
        assertEquals("Audiobooks", creds.audioFolderName)
    }

    @Test
    fun parsesClientSecretInstalledJson() {
        val clientSecretJson = """{"installed":{"client_id":"cid.apps","client_secret":"sec-9"}}"""
        val res = PairingParser.parseJsonString(clientSecretJson)
        assertTrue(res is ParsedQrOrUrl.ClientSecretOnly)
        val cs = res as ParsedQrOrUrl.ClientSecretOnly
        assertEquals("cid.apps", cs.clientId)
        assertEquals("sec-9", cs.clientSecret)
        assertEquals("installed", cs.clientType)

        val webSecretJson = """{"web":{"client_id":"wcid.apps","client_secret":"wsec-9"}}"""
        val wres = PairingParser.parseJsonString(webSecretJson)
        assertTrue(wres is ParsedQrOrUrl.ClientSecretOnly)
        assertEquals("web", (wres as ParsedQrOrUrl.ClientSecretOnly).clientType)
    }

    @Test
    fun extractsOAuthCodeFromRedirect() {
        assertEquals(
            "4/0AbcXYZ",
            PairingParser.extractOAuthCode("http://127.0.0.1:1/callback?code=4%2F0AbcXYZ&scope=drive"),
        )
        assertNotNull(PairingParser.extractOAuthCode("4/rawCode"))
        assertNull(PairingParser.extractOAuthCode("   "))
    }

    @Test
    fun parsesDriveFolderUrlsAndIds() {
        assertEquals("root", PairingParser.parseDriveFolderId(""))
        assertEquals("root", PairingParser.parseDriveFolderId("My Drive"))
        assertEquals(
            "1AbCdEfGhIjKlMnOpQrS",
            PairingParser.parseDriveFolderId("https://drive.google.com/drive/folders/1AbCdEfGhIjKlMnOpQrS?usp=sharing"),
        )
        assertEquals(
            "1OpenIdExample12345",
            PairingParser.parseDriveFolderId("https://drive.google.com/open?id=1OpenIdExample12345"),
        )
        assertNull(PairingParser.parseDriveFolderId("invalid folder!"))
    }

    @Test
    fun normalizesProxyUrlsMissingScheme() {
        assertEquals(
            "https://gdrivestream-oauth.example.workers.dev",
            com.gdrivestream.audio.model.DriveCreds.normalizeProxyUrl("gdrivestream-oauth.example.workers.dev/"),
        )
        assertEquals(
            "https://gdrivestream-oauth.example.workers.dev",
            com.gdrivestream.audio.model.DriveCreds.normalizeProxyUrl("  https://gdrivestream-oauth.example.workers.dev  "),
        )
        assertEquals("", com.gdrivestream.audio.model.DriveCreds.normalizeProxyUrl("   "))
    }
}
