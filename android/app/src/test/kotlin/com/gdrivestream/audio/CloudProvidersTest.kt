package com.gdrivestream.audio.data

import com.gdrivestream.audio.model.CloudProvider
import com.gdrivestream.audio.model.DriveCreds
import com.gdrivestream.audio.model.DriveItem
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudProvidersTest {

    @Test
    fun credsRoundTripPreservesAllMultiCloudFields() {
        val dbx = DriveCreds(
            provider = CloudProvider.DROPBOX.id,
            authMode = "oauth",
            profileName = "Personal Dropbox",
            clientId = "dbx-app-key-123",
            refreshToken = "dbx-refresh-tok",
            accessToken = "dbx-access-tok",
            rootFolderId = "",
            rootFolderName = "Dropbox",
            audioFolderId = "/audiobooks",
            audioFolderName = "Audiobooks",
            syncProgressToDrive = true,
        )
        assertTrue(dbx.hasValidAuth())
        assertEquals("Dropbox", dbx.providerDisplayName())
        val dbxParsed = DriveCreds.fromJson(dbx.toJson())
        assertEquals(CloudProvider.DROPBOX, dbxParsed.cloudProvider())
        assertEquals("Personal Dropbox", dbxParsed.accountDisplayTitle())
        assertEquals("", dbxParsed.rootFolderId)
        assertEquals("/audiobooks", dbxParsed.audioFolderId)

        val wd = DriveCreds(
            provider = CloudProvider.WEBDAV.id,
            authMode = "webdav",
            webdavUrl = "https://cloud.example.com/remote.php/dav/files/alice/",
            webdavUsername = "alice",
            webdavPassword = "app-password-999",
            rootFolderId = "/Books",
            rootFolderName = "Books",
        )
        assertTrue(wd.hasValidAuth())
        assertEquals("WebDAV", wd.providerDisplayName())
        val wdParsed = DriveCreds.fromJson(wd.toJson())
        assertEquals(CloudProvider.WEBDAV, wdParsed.cloudProvider())
        assertEquals("webdav", wdParsed.authMode)
        assertEquals("https://cloud.example.com/remote.php/dav/files/alice", wdParsed.webdavUrl)
        assertEquals("alice", wdParsed.webdavUsername)
        assertEquals("app-password-999", wdParsed.webdavPassword)
        assertEquals("/Books", wdParsed.rootFolderId)
    }

    @Test
    fun parsesProviderSpecificRootFolders() {
        assertEquals("", PairingParser.parseRootFolderForProvider(CloudProvider.DROPBOX, ""))
        assertEquals("", PairingParser.parseRootFolderForProvider(CloudProvider.DROPBOX, "/"))
        assertEquals("", PairingParser.parseRootFolderForProvider(CloudProvider.DROPBOX, "root"))
        assertEquals(
            "/Audiobooks/SciFi",
            PairingParser.parseRootFolderForProvider(CloudProvider.DROPBOX, "https://www.dropbox.com/home/Audiobooks/SciFi?preview=x"),
        )
        assertEquals("/Podcasts", PairingParser.parseRootFolderForProvider(CloudProvider.DROPBOX, "Podcasts/"))

        assertEquals("root", PairingParser.parseRootFolderForProvider(CloudProvider.ONEDRIVE, ""))
        assertEquals("ITEM123!456", PairingParser.parseRootFolderForProvider(CloudProvider.ONEDRIVE, "https://onedrive.live.com/?id=ITEM123!456&cid=ABC"))

        assertEquals("/", PairingParser.parseRootFolderForProvider(CloudProvider.WEBDAV, ""))
        assertEquals("/Audio", PairingParser.parseRootFolderForProvider(CloudProvider.WEBDAV, "Audio/"))
    }

    @Test
    fun mapsDropboxAndOneDriveItemsProperly() {
        val dbxFolder = JSONObject().apply {
            put(".tag", "folder")
            put("name", "Dune")
            put("path_lower", "/audiobooks/dune")
        }
        val dbxTrack = JSONObject().apply {
            put(".tag", "file")
            put("name", "01 Chapter One.m4b")
            put("path_lower", "/audiobooks/dune/01 chapter one.m4b")
            put("size", 123456L)
        }
        val fItem = DriveItem.fromDropboxJson(dbxFolder)
        val tItem = DriveItem.fromDropboxJson(dbxTrack)
        assertTrue(fItem.isFolder)
        assertEquals("/audiobooks/dune", fItem.id)
        assertFalse(tItem.isFolder)
        assertTrue(tItem.isAudio)
        assertEquals("m4b", tItem.ext)
        assertEquals(123456L, tItem.size)

        val odItemObj = JSONObject().apply {
            put("id", "01ABC999")
            put("name", "Part 02.mp3")
            put("size", 9988L)
            put("file", JSONObject().put("mimeType", "audio/mpeg"))
        }
        val odItem = DriveItem.fromOneDriveJson(odItemObj)
        assertFalse(odItem.isFolder)
        assertTrue(odItem.isAudio)
        assertEquals("01ABC999", odItem.id)
        assertEquals("mp3", odItem.ext)
    }

    @Test
    fun parsesWebDavPropfindXmlAndFiltersSelf() {
        val target = CloudProviders.webdavResolveTarget(
            baseUrl = "https://cloud.example.com/remote.php/dav/files/alice",
            pathOrId = "/Audiobooks",
            isDir = true,
        )
        assertEquals("https://cloud.example.com/remote.php/dav/files/alice/Audiobooks/", target.url)
        assertEquals("/remote.php/dav/files/alice/Audiobooks", target.normalizedFullPath)

        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/remote.php/dav/files/alice/Audiobooks/</d:href>
                <d:propstat>
                  <d:prop>
                    <d:resourcetype><d:collection/></d:resourcetype>
                  </d:prop>
                </d:propstat>
              </d:response>
              <d:response>
                <d:href>/remote.php/dav/files/alice/Audiobooks/Sci%20Fi/</d:href>
                <d:propstat>
                  <d:prop>
                    <d:displayname>Sci Fi</d:displayname>
                    <d:resourcetype><d:collection/></d:resourcetype>
                  </d:prop>
                </d:propstat>
              </d:response>
              <d:response>
                <d:href>/remote.php/dav/files/alice/Audiobooks/.gdrivestream_sync/</d:href>
                <d:propstat>
                  <d:prop>
                    <d:resourcetype><d:collection/></d:resourcetype>
                  </d:prop>
                </d:propstat>
              </d:response>
              <d:response>
                <d:href>/remote.php/dav/files/alice/Audiobooks/Book%2001.mp3</d:href>
                <d:propstat>
                  <d:prop>
                    <d:getcontentlength>4096000</d:getcontentlength>
                    <d:getcontenttype>audio/mpeg</d:getcontenttype>
                  </d:prop>
                </d:propstat>
              </d:response>
            </d:multistatus>
        """.trimIndent()

        val items = CloudProviders.parseWebDavPropfind(
            xml = xml,
            basePathPrefix = target.basePathPrefix,
            requestedNormPath = target.normalizedFullPath,
            excludeSelf = true,
        )
        assertEquals(2, items.size)
        val dir = items.first { it.isFolder }
        assertEquals("Sci Fi", dir.name)
        assertEquals("/Audiobooks/Sci Fi", dir.id)

        val audio = items.first { !it.isFolder }
        assertEquals("Book 01.mp3", audio.name)
        assertEquals("/Audiobooks/Book 01.mp3", audio.id)
        assertTrue(audio.isAudio)
        assertEquals(4096000L, audio.size)
    }

    @Test
    fun buildsOAuthConsentUrlsAndEncodesDropboxArg() {
        val dbxUrl = CloudProviders.buildConsentUrl(
            CloudProvider.DROPBOX,
            "dbx-key",
            "http://127.0.0.1:8080/callback",
            "chal123",
        )
        assertTrue(dbxUrl.startsWith("https://www.dropbox.com/oauth2/authorize?"))
        assertTrue(dbxUrl.contains("token_access_type=offline"))

        val odUrl = CloudProviders.buildConsentUrl(
            CloudProvider.ONEDRIVE,
            "od-client",
            "http://127.0.0.1:8080/callback",
            "chal456",
        )
        assertTrue(odUrl.startsWith("https://login.microsoftonline.com/common/oauth2/v2.0/authorize?"))
        assertTrue(odUrl.contains("Files.ReadWrite.AppFolder"))

        val arg = CloudProviders.encodeDropboxApiArg(JSONObject().put("path", "/Books/Café.epub"))
        assertFalse(arg.any { it.code >= 0x80 })
        assertTrue(arg.contains("\\u00e9"))
    }
}
