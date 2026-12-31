package com.gdrivestream.audio.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gdrivestream.audio.data.CloudProviders
import com.gdrivestream.audio.data.NaturalSort
import com.gdrivestream.audio.model.CloudProvider
import com.gdrivestream.audio.model.ThemeMode

/**
 * Grouped system-native Settings surface free of nested bordered cards.
 * Uses clean tonal surfaces, subtle 0.5dp hairline dividers, and segmented controls.
 */
@Composable
fun SettingsScreen(
    ui: MainUiState,
    vm: PlayerControllerViewModel,
    onNativeGoogleSignIn: () -> Unit,
    onScanQr: () -> Unit,
    onPickAuthJson: () -> Unit,
    onPickLocalAudio: () -> Unit,
    onLaunchOAuthUrl: (String) -> Unit,
    onExportBookmarks: () -> Unit,
) {
    val scroll = rememberScrollState()
    val clipboard = LocalClipboardManager.current
    val isSignedIn = ui.creds?.hasValidAuth() == true
    var webdavProfileInput by remember { mutableStateOf("") }
    var showAdvancedOptions by rememberSaveable {
        mutableStateOf(!ui.hasBuiltInPublisherClient && ui.webClientIdInput.isBlank())
    }

    var diagReport by remember { mutableStateOf<String?>(null) }
    var diagChecks by remember { mutableStateOf(emptyList<PlayerControllerViewModel.DiagnosticCheck>()) }
    var copiedDiag by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .navigationBarsPadding()
            .padding(top = 8.dp, bottom = 40.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // Group 1: Appearance
        SettingsGroup(title = "Appearance") {
            Text(
                text = "Theme",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = GdsColors.TextPrimary,
            )
            Spacer(Modifier.height(8.dp))
            val curTheme = ThemeMode.fromId(ui.prefs.themeMode)
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = GdsColors.CardAlt,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    ThemeMode.entries.forEach { mode ->
                        val selected = curTheme == mode
                        Surface(
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(9.dp),
                            color = if (selected) GdsColors.Accent else Color.Transparent,
                            onClick = { vm.setThemeMode(mode) },
                        ) {
                            Text(
                                text = mode.label,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) Color.White else GdsColors.TextMuted,
                                modifier = Modifier.padding(vertical = 10.dp).fillMaxWidth(),
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

        // Group 2: Cloud Storage Accounts
        SettingsGroup(title = "Cloud Storage Accounts") {
            if (ui.savedAccounts.isNotEmpty()) {
                ui.savedAccounts.forEachIndexed { idx, acc ->
                    val active = ui.creds?.effectiveAccountId() == acc.effectiveAccountId()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { if (!active) vm.switchCloudAccount(acc.effectiveAccountId()) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(if (active) GdsColors.Green else GdsColors.BorderBright, CircleShape),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = acc.accountDisplayTitle(),
                                fontSize = 14.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) GdsColors.Accent else GdsColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = buildString {
                                    append(acc.providerDisplayName())
                                    if (!acc.rootFolderName.isNullOrBlank()) append(" · ${acc.rootFolderName}")
                                    if (active) append(" · Active")
                                },
                                fontSize = 11.sp,
                                color = GdsColors.TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (!active) {
                            TextButton(onClick = { vm.switchCloudAccount(acc.effectiveAccountId()) }) {
                                Text("Switch", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = GdsColors.Accent)
                            }
                        }
                        IconButton(
                            onClick = { vm.removeCloudAccount(acc.effectiveAccountId()) },
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteOutline,
                                contentDescription = "Remove ${acc.accountDisplayTitle()}",
                                tint = GdsColors.DangerText,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                    if (idx < ui.savedAccounts.lastIndex) {
                        SettingsHairline()
                    }
                }
                SettingsHairline(modifier = Modifier.padding(vertical = 8.dp))
            }

            if (isSignedIn) {
                val c = ui.creds!!
                val cp = c.cloudProvider()
                val rootHint = when (cp) {
                    CloudProvider.DROPBOX -> "Dropbox path (e.g. /Audiobooks or empty)"
                    CloudProvider.ONEDRIVE -> "OneDrive folder ID ('root' default)"
                    CloudProvider.WEBDAV -> "WebDAV folder path ('/' default)"
                    CloudProvider.GDRIVE -> "Drive Root Folder ('root' or URL)"
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = ui.folderUrlInput,
                        onValueChange = { vm.updateOAuthInputs(folderUrl = it) },
                        label = { Text(rootHint, fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    TonalActionChip(label = "Save", onClick = { vm.applyFolderScopeUpdate() })
                }
                SettingsHairline(modifier = Modifier.padding(vertical = 12.dp))
                Text(
                    text = "Add another cloud account",
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.sp,
                    color = GdsColors.TextPrimary,
                )
                Spacer(Modifier.height(8.dp))
            } else {
                Text(
                    text = "Connect Google Drive, Dropbox, OneDrive, or WebDAV/Nextcloud, or scan your Kindle QR below.",
                    fontSize = 12.sp,
                    color = GdsColors.TextMuted,
                )
                Spacer(Modifier.height(10.dp))
            }

            // Segmented provider tray
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = GdsColors.CardAlt,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(
                        CloudProvider.GDRIVE to "Drive",
                        CloudProvider.DROPBOX to "Dropbox",
                        CloudProvider.ONEDRIVE to "OneDrive",
                        CloudProvider.WEBDAV to "WebDAV",
                    ).forEach { (prov, label) ->
                        val selected = ui.selectedLoginProvider == prov
                        Surface(
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(9.dp),
                            color = if (selected) GdsColors.Accent else Color.Transparent,
                            onClick = { vm.updateOAuthInputs(selectedLoginProvider = prov) },
                        ) {
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) Color.White else GdsColors.TextMuted,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                modifier = Modifier.padding(vertical = 9.dp).fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            when (ui.selectedLoginProvider) {
                CloudProvider.GDRIVE -> {
                    Button(
                        onClick = {
                            if (ui.webClientIdInput.isBlank()) {
                                showAdvancedOptions = true
                                vm.showBanner("Enter a Web Client ID once under Advanced Setup (or use Browser OAuth).", isError = true)
                            } else {
                                onNativeGoogleSignIn()
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = GdsColors.LightButtonBg,
                            contentColor = GdsColors.LightButtonContent,
                        ),
                    ) {
                        GoogleGIcon(modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Log in with Google", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    }
                }

                CloudProvider.DROPBOX -> {
                    Text(
                        text = "Dropbox App Console redirect URI: http://127.0.0.1",
                        fontSize = 11.sp,
                        color = GdsColors.TextMuted,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = ui.dropboxAppKeyInput,
                        onValueChange = { vm.updateOAuthInputs(dropboxAppKey = it) },
                        label = { Text("Dropbox App Key") },
                        placeholder = { Text("e.g. abc123xyz456") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = ui.folderUrlInput,
                        onValueChange = { vm.updateOAuthInputs(folderUrl = it) },
                        label = { Text("Dropbox Root Path (optional, e.g. /Audiobooks)") },
                        placeholder = { Text("/Audiobooks or leave blank") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = { vm.prepareOAuthConsentUrl(CloudProvider.DROPBOX)?.let(onLaunchOAuthUrl) },
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Sign in with Dropbox", fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = ui.callbackUrlInput,
                        onValueChange = { vm.updateOAuthInputs(callbackUrl = it) },
                        label = { Text("Manual callback URL fallback") },
                        placeholder = { Text("http://127.0.0.1:.../callback?code=...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    TonalFullWidthButton(label = "Complete Dropbox Sign-In", onClick = { vm.finishManualOAuth() })
                }

                CloudProvider.ONEDRIVE -> {
                    Text(
                        text = "Microsoft Entra PKCE redirect URI: http://127.0.0.1",
                        fontSize = 11.sp,
                        color = GdsColors.TextMuted,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = ui.onedriveClientIdInput,
                        onValueChange = { vm.updateOAuthInputs(onedriveClientId = it) },
                        label = { Text("Microsoft Application (Client) ID") },
                        placeholder = { Text("00000000-0000-0000-0000-000000000000") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = ui.folderUrlInput,
                        onValueChange = { vm.updateOAuthInputs(folderUrl = it) },
                        label = { Text("OneDrive Root Folder ID (default 'root')") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = { vm.prepareOAuthConsentUrl(CloudProvider.ONEDRIVE)?.let(onLaunchOAuthUrl) },
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Sign in with OneDrive", fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = ui.callbackUrlInput,
                        onValueChange = { vm.updateOAuthInputs(callbackUrl = it) },
                        label = { Text("Manual callback URL fallback") },
                        placeholder = { Text("http://127.0.0.1:.../callback?code=...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    TonalFullWidthButton(label = "Complete OneDrive Sign-In", onClick = { vm.finishManualOAuth() })
                }

                CloudProvider.WEBDAV -> {
                    var selectedPresetId by rememberSaveable { mutableStateOf("") }
                    val selectedPreset = CloudProviders.WEBDAV_PRESETS.firstOrNull { it.id == selectedPresetId }
                    Text(
                        text = "Connect Nextcloud, Synology NAS, Koofr, pCloud, or custom WebDAV / rclone servers.",
                        fontSize = 11.sp,
                        color = GdsColors.TextMuted,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        CloudProviders.WEBDAV_PRESETS.forEach { preset ->
                            val active = selectedPresetId == preset.id
                            Surface(
                                modifier = Modifier.defaultMinSize(minHeight = 40.dp),
                                shape = RoundedCornerShape(999.dp),
                                color = if (active) GdsColors.Accent else GdsColors.CardAlt,
                                onClick = {
                                    selectedPresetId = preset.id
                                    if (webdavProfileInput.isBlank() || CloudProviders.WEBDAV_PRESETS.any { it.label == webdavProfileInput }) {
                                        webdavProfileInput = preset.label
                                    }
                                    vm.updateOAuthInputs(webdavUrl = preset.exampleUrl, folderUrl = preset.defaultRoot)
                                },
                            ) {
                                Text(
                                    text = preset.label,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = if (active) Color.White else GdsColors.TextPrimary,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                )
                            }
                        }
                    }
                    if (selectedPreset != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(text = selectedPreset.note, fontSize = 11.sp, color = GdsColors.BlueBadgeText)
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = webdavProfileInput,
                        onValueChange = { webdavProfileInput = it },
                        label = { Text("Display Name (optional, e.g. Nextcloud)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = ui.webdavUrlInput,
                        onValueChange = { vm.updateOAuthInputs(webdavUrl = it) },
                        label = { Text("WebDAV Server URL") },
                        placeholder = { Text("https://cloud.example.com/remote.php/dav/files/user") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = ui.webdavUserInput,
                        onValueChange = { vm.updateOAuthInputs(webdavUser = it) },
                        label = { Text("Username") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = ui.webdavPassInput,
                        onValueChange = { vm.updateOAuthInputs(webdavPass = it) },
                        label = { Text("Password / App Password") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = ui.folderUrlInput,
                        onValueChange = { vm.updateOAuthInputs(folderUrl = it) },
                        label = { Text("Root Path (default '/')") },
                        placeholder = { Text("/ or /Audiobooks") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = { vm.connectWebDav(profileName = webdavProfileInput) },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Test & Connect WebDAV", fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            TonalFullWidthButton(
                label = "Or Play File from Phone Storage",
                icon = Icons.Default.AudioFile,
                onClick = onPickLocalAudio,
            )
        }

        // Group 3: Kindle Wi-Fi & QR Pairing
        SettingsGroup(title = "Kindle Wi-Fi & QR") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Link Kindle via Local Wi-Fi",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    color = GdsColors.TextPrimary,
                )
                val statusStr = when {
                    ui.lastKindlePushedHost != null || ui.lan != null -> "Linked"
                    ui.pendingKindleSetupLan != null -> "Queued"
                    else -> null
                }
                if (statusStr != null) {
                    Text(
                        text = statusStr,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (statusStr == "Linked") GdsColors.Green else GdsColors.Accent,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "On Kindle open Tools → Google Drive Stream → Phone Player & Sync, then scan the QR code.",
                fontSize = 12.sp,
                color = GdsColors.TextMuted,
            )
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onScanQr,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isSignedIn) GdsColors.GreenStrong else GdsColors.Accent,
                ),
            ) {
                Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (isSignedIn) "Scan Kindle QR to Link (${ui.creds?.providerDisplayName()})" else "Scan Kindle QR to Link & Sign In",
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
            }
            ui.lastKindlePushedHost?.let { host ->
                Spacer(Modifier.height(6.dp))
                Text("Sent ${ui.creds?.providerDisplayName() ?: "cloud"} credentials to Kindle at $host.", fontSize = 12.sp, color = GdsColors.GreenText)
            }
            ui.pendingKindleSetupLan?.let { pending ->
                Spacer(Modifier.height(6.dp))
                Text("Queued Kindle at ${pending.baseUrl} — finishes automatically on sign-in.", fontSize = 12.sp, color = GdsColors.Accent)
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = ui.lanUrlInput,
                    onValueChange = { vm.updateOAuthInputs(lanUrl = it) },
                    placeholder = { Text("http://192.168.1.42:8765/?pin=123456", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = { vm.pushCurrentCredsToKindleUrl() },
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Text(if (isSignedIn) "Send" else "Pair")
                }
            }
        }

        // Group 4: Playback & Sync
        SettingsGroup(title = "Playback & Sync") {
            Text(ui.syncStatusText, fontSize = 12.sp, color = GdsColors.TextMuted)
            Spacer(Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { vm.syncAll(interactive = true) },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 44.dp),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text("Sync Now", fontWeight = FontWeight.Medium)
                }
                TonalActionChip(
                    label = "Export .md",
                    modifier = Modifier.weight(1f),
                    onClick = onExportBookmarks,
                )
            }

            SettingsHairline(modifier = Modifier.padding(vertical = 12.dp))

            Text("Skip Forward / Back", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = GdsColors.TextPrimary)
            Spacer(Modifier.height(8.dp))
            Surface(shape = RoundedCornerShape(10.dp), color = GdsColors.CardAlt, modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.fillMaxWidth().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(15, 30, 45, 60).forEach { sec ->
                        val selected = ui.prefs.skipSeconds == sec
                        Surface(
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) GdsColors.Accent else Color.Transparent,
                            onClick = { vm.setSkipSeconds(sec) },
                        ) {
                            Text(
                                text = "${sec}s",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (selected) Color.White else GdsColors.TextMuted,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                                modifier = Modifier.padding(vertical = 8.dp).fillMaxWidth(),
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }

            SettingsHairline(modifier = Modifier.padding(vertical = 12.dp))

            Text("Loudness Boost", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = GdsColors.TextPrimary)
            Spacer(Modifier.height(8.dp))
            Surface(shape = RoundedCornerShape(10.dp), color = GdsColors.CardAlt, modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.fillMaxWidth().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(0, 3, 6, 9, 12).forEach { db ->
                        val selected = ui.prefs.boostDb == db
                        Surface(
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) GdsColors.Accent else Color.Transparent,
                            onClick = { vm.setBoostDb(db) },
                        ) {
                            Text(
                                text = if (db == 0) "Off" else "+${db}dB",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (selected) Color.White else GdsColors.TextMuted,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                                modifier = Modifier.padding(vertical = 8.dp).fillMaxWidth(),
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }

            SettingsHairline(modifier = Modifier.padding(vertical = 12.dp))

            SettingsSwitchRow(
                title = "Smart rewind after pauses",
                subtitle = "Step back briefly after pausing 30s or longer",
                checked = ui.prefs.smartRewind,
                onCheckedChange = { vm.setSmartRewind(it) },
            )
            SettingsHairline()
            SettingsSwitchRow(
                title = "Skip silent pauses",
                subtitle = "Trim long gaps between sentences",
                checked = ui.prefs.skipSilence,
                onCheckedChange = { vm.setSkipSilence(it) },
            )
            SettingsHairline()
            SettingsSwitchRow(
                title = "Fetch missing covers",
                subtitle = "Looks up iTunes & Open Library when art isn't embedded",
                checked = ui.prefs.autoFetchCovers,
                onCheckedChange = { vm.setAutoFetchCovers(it) },
            )
            SettingsHairline()
            SettingsSwitchRow(
                title = "Shake to extend sleep timer",
                subtitle = "Adds +5 minutes when sleep timer is active",
                checked = ui.prefs.shakeToExtendSleep,
                onCheckedChange = { vm.setShakeToExtendSleep(it) },
            )
        }

        // Group 5: Downloads & Storage
        val dlCount = ui.offlineState.books.size
        val dlBytes = NaturalSort.formatBytes(ui.offlineState.totalStorageBytes)
        SettingsGroup(title = "Downloads & Storage") {
            Text(
                text = if (dlCount == 0) "No offline books saved." else "$dlCount book(s) · $dlBytes stored on device",
                fontSize = 12.sp,
                color = GdsColors.TextMuted,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
            Spacer(Modifier.height(6.dp))
            SettingsSwitchRow(
                title = "Download on Wi-Fi only",
                checked = ui.prefs.offlineWifiOnly,
                onCheckedChange = { vm.setOfflineWifiOnly(it) },
            )
            SettingsHairline()
            SettingsSwitchRow(
                title = "Auto-delete finished downloads",
                checked = ui.prefs.autoDeleteOfflineOnFinish,
                onCheckedChange = { vm.setAutoDeleteOfflineOnFinish(it) },
            )
            Spacer(Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TonalActionChip(
                    label = "Clear Downloads",
                    enabled = ui.offlineState.books.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                    onClick = { vm.clearAllOfflineBooks() },
                )
                TonalActionChip(
                    label = "Clear Cover Cache",
                    modifier = Modifier.weight(1f),
                    onClick = { vm.clearCoverCache() },
                )
            }
        }

        // Group 6: Advanced / Custom OAuth
        SettingsGroup(title = "Advanced / Custom OAuth") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showAdvancedOptions = !showAdvancedOptions },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Custom OAuth Client & API Keys", fontWeight = FontWeight.Medium, fontSize = 14.sp, color = GdsColors.TextPrimary)
                TextButton(onClick = { showAdvancedOptions = !showAdvancedOptions }) {
                    Text(if (showAdvancedOptions) "Hide" else "Show", fontSize = 12.sp, color = GdsColors.Accent)
                }
            }

            AnimatedVisibility(
                visible = showAdvancedOptions,
                enter = fadeIn(GdsMotion.CalmFadeTween) + expandVertically(GdsMotion.CalmSizeSpring),
                exit = fadeOut(GdsMotion.CalmFadeTween) + shrinkVertically(GdsMotion.CalmSizeSpring),
            ) {
                Column(modifier = Modifier.padding(top = 10.dp)) {
                    Surface(shape = RoundedCornerShape(10.dp), color = GdsColors.CardAlt, modifier = Modifier.fillMaxWidth()) {
                        Row(modifier = Modifier.fillMaxWidth().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf(
                                "native_google" to "Device Picker",
                                "oauth" to "Browser OAuth",
                                "api_key" to "API Key",
                            ).forEach { (mode, label) ->
                                val active = ui.authModeTab == mode
                                Surface(
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (active) GdsColors.Accent else Color.Transparent,
                                    onClick = { vm.updateOAuthInputs(authModeTab = mode) },
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = if (active) Color.White else GdsColors.TextMuted,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(vertical = 8.dp).fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))

                    when (ui.authModeTab) {
                        "native_google" -> {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = GdsColors.CardAlt,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = "APK SHA-1: ${ui.apkSha1}",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            color = GdsColors.TextMuted,
                                            modifier = Modifier.weight(1f),
                                        )
                                        IconButton(onClick = {
                                            clipboard.setText(AnnotatedString(ui.apkSha1))
                                            vm.showBanner("Copied APK SHA-1 fingerprint.")
                                        }) {
                                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy SHA-1", tint = GdsColors.Accent, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                    TonalFullWidthButton(
                                        label = "Import client_secret_*.json / gdrivestream_auth.json",
                                        onClick = onPickAuthJson,
                                    )
                                    OutlinedTextField(
                                        value = ui.webClientIdInput,
                                        onValueChange = { vm.updateOAuthInputs(webClientId = it) },
                                        label = { Text("Web OAuth Client ID") },
                                        placeholder = { Text("xxxx.apps.googleusercontent.com") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    OutlinedTextField(
                                        value = ui.tokenProxyUrlInput,
                                        onValueChange = { vm.updateOAuthInputs(tokenProxyUrl = it) },
                                        label = { Text("Stateless Token Broker URL (Cloudflare Worker)") },
                                        placeholder = { Text("https://gdrivestream-oauth.example.workers.dev") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    OutlinedTextField(
                                        value = ui.webClientSecretInput,
                                        onValueChange = { vm.updateOAuthInputs(webClientSecret = it) },
                                        label = { Text("OR Web Client Secret (if no Broker URL)") },
                                        placeholder = { Text("GOCSPX-...") },
                                        visualTransformation = PasswordVisualTransformation(),
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    OutlinedTextField(
                                        value = ui.folderUrlInput,
                                        onValueChange = { vm.updateOAuthInputs(folderUrl = it) },
                                        label = { Text("Drive Root Folder (default 'root')") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }

                        "oauth" -> {
                            TonalFullWidthButton(
                                label = "Load Desktop client_secret_*.json / gdrivestream_auth.json",
                                onClick = onPickAuthJson,
                            )
                            Spacer(Modifier.height(6.dp))
                            OutlinedTextField(
                                value = ui.clientIdInput,
                                onValueChange = { vm.updateOAuthInputs(clientId = it) },
                                label = { Text("Desktop OAuth Client ID") },
                                placeholder = { Text("xxxx.apps.googleusercontent.com") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(6.dp))
                            OutlinedTextField(
                                value = ui.clientSecretInput,
                                onValueChange = { vm.updateOAuthInputs(clientSecret = it) },
                                label = { Text("OAuth Client Secret (optional)") },
                                placeholder = { Text("GOCSPX-...") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(6.dp))
                            OutlinedTextField(
                                value = ui.folderUrlInput,
                                onValueChange = { vm.updateOAuthInputs(folderUrl = it) },
                                label = { Text("Drive Root Folder (default 'root')") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(8.dp))
                            Button(
                                onClick = { vm.prepareOAuthConsentUrl()?.let(onLaunchOAuthUrl) },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Text("Log in via Browser (Desktop OAuth)", fontWeight = FontWeight.SemiBold)
                            }
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = ui.callbackUrlInput,
                                onValueChange = { vm.updateOAuthInputs(callbackUrl = it) },
                                label = { Text("Manual OAuth Redirected URL fallback") },
                                placeholder = { Text("http://127.0.0.1:.../callback?code=...") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(6.dp))
                            TonalFullWidthButton(label = "Complete Manual Sign-In", onClick = { vm.finishManualOAuth() })
                        }

                        else -> {
                            OutlinedTextField(
                                value = ui.folderUrlInput,
                                onValueChange = { vm.updateOAuthInputs(folderUrl = it) },
                                label = { Text("Link-Shared Folder URL or ID") },
                                placeholder = { Text("https://drive.google.com/drive/folders/...") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(6.dp))
                            OutlinedTextField(
                                value = ui.apiKeyInput,
                                onValueChange = { vm.updateOAuthInputs(apiKey = it) },
                                label = { Text("Google Drive API Key") },
                                placeholder = { Text("AIzaSy...") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(8.dp))
                            Button(
                                onClick = { vm.saveApiKeyCredentials() },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Text("Connect Shared Folder", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }

        // Group 7: Diagnostics
        SettingsGroup(title = "Diagnostics") {
            Text(
                text = "Checks cloud auth, Kindle link, local cache, notifications, audio effects, and cover lookup without exposing tokens.",
                fontSize = 12.sp,
                color = GdsColors.TextMuted,
            )
            Spacer(Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val (report, checks) = vm.runSelfDiagnostics()
                        diagReport = report
                        diagChecks = checks
                        copiedDiag = false
                    },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("Run Self-Check", fontWeight = FontWeight.SemiBold)
                }
                if (diagReport != null) {
                    TonalActionChip(
                        label = if (copiedDiag) "Copied!" else "Copy Report",
                        icon = Icons.Default.ContentCopy,
                        onClick = {
                            clipboard.setText(AnnotatedString(diagReport!!))
                            copiedDiag = true
                        },
                    )
                }
            }
            if (diagChecks.isNotEmpty()) {
                val okCount = diagChecks.count { it.ok }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "$okCount / ${diagChecks.size} checks ready",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (okCount == diagChecks.size) GdsColors.Green else GdsColors.StreakGold,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
                Spacer(Modifier.height(6.dp))
                diagChecks.forEach { check ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = if (check.ok) Icons.Default.CheckCircle else Icons.Default.Warning,
                            contentDescription = if (check.ok) "Ready" else "Warning",
                            tint = if (check.ok) GdsColors.Green else GdsColors.StreakGold,
                            modifier = Modifier.size(16.dp).padding(top = 2.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(check.label, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = GdsColors.TextPrimary)
                            Text(check.detail, fontSize = 11.sp, color = GdsColors.TextMuted)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsGroup(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = GdsColors.Accent,
            modifier = Modifier.padding(start = 6.dp, bottom = 6.dp),
        )
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = GdsColors.Card,
            border = if (GdsColors.isAmoled) BorderStroke(0.75.dp, GdsColors.Border) else null,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                content = content,
            )
        }
    }
}

@Composable
private fun SettingsHairline(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier,
        thickness = 0.5.dp,
        color = GdsColors.Border.copy(alpha = if (GdsColors.isAmoled) 0.8f else 0.45f),
    )
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, fontSize = 14.sp, color = GdsColors.TextPrimary)
            if (subtitle != null) {
                Text(text = subtitle, fontSize = 11.sp, color = GdsColors.TextMuted)
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun TonalActionChip(
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onClick: () -> Unit,
) {
    val interact = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interact,
        shape = RoundedCornerShape(10.dp),
        color = GdsColors.CardAlt.copy(alpha = if (enabled) 1f else 0.45f),
        modifier = modifier
            .defaultMinSize(minHeight = 44.dp)
            .pressDetent(interact, pressedScale = 0.96f),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = GdsColors.TextPrimary)
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = if (enabled) GdsColors.TextPrimary else GdsColors.TextMuted,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun TonalFullWidthButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onClick: () -> Unit,
) {
    val interact = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        interactionSource = interact,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 46.dp)
            .pressDetent(interact, pressedScale = 0.985f),
        shape = RoundedCornerShape(12.dp),
        color = GdsColors.CardAlt,
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = GdsColors.Accent, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = GdsColors.TextPrimary)
        }
    }
}
