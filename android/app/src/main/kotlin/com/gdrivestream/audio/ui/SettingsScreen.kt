package com.gdrivestream.audio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gdrivestream.audio.data.CloudProviders
import com.gdrivestream.audio.model.CloudProvider
import com.gdrivestream.audio.model.ThemeMode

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
    // Initialize once: keying this on the text field caused the panel to collapse
    // mid-typing (every keystroke re-created the state as `false`).
    var showAdvancedOptions by rememberSaveable {
        mutableStateOf(!ui.hasBuiltInPublisherClient && ui.webClientIdInput.isBlank())
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .navigationBarsPadding()
            .padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Cloud Storage Accounts & Active Source Switcher
        GdsCard(
            borderColor = if (isSignedIn) GdsColors.GreenBorder else GdsColors.Accent,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Cloud Storage Accounts", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                StatusBadge(
                    text = if (isSignedIn) "${ui.creds?.providerDisplayName()} Connected" else "Not Connected",
                    textColor = if (isSignedIn) GdsColors.GreenText else GdsColors.WarnText,
                    bgColor = if (isSignedIn) GdsColors.GreenBg else GdsColors.WarnBg,
                    borderColor = if (isSignedIn) GdsColors.GreenBorder else GdsColors.WarnBorder,
                )
            }
            Spacer(Modifier.height(6.dp))

            if (ui.savedAccounts.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ui.savedAccounts.forEach { acc ->
                        val active = ui.creds?.effectiveAccountId() == acc.effectiveAccountId()
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (active) GdsColors.ActiveAccountBg else GdsColors.CardAlt,
                            border = BorderStroke(1.dp, if (active) GdsColors.Accent else GdsColors.Border),
                            onClick = { if (!active) vm.switchCloudAccount(acc.effectiveAccountId()) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = if (active) "Active account" else "Saved account",
                                    tint = if (active) GdsColors.GreenText else GdsColors.TextMuted.copy(alpha = 0.4f),
                                    modifier = Modifier.size(18.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = acc.accountDisplayTitle(),
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = GdsColors.TextPrimary,
                                    )
                                    Text(
                                        text = "${acc.providerDisplayName()} · Root: ${acc.rootFolderName}",
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = GdsColors.TextMuted,
                                    )
                                }
                                if (active) {
                                    StatusBadge(
                                        text = "Active",
                                        textColor = GdsColors.GreenText,
                                        bgColor = GdsColors.GreenBg,
                                        borderColor = GdsColors.GreenBorder,
                                    )
                                } else {
                                    Text("Switch", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = GdsColors.Accent)
                                }
                                IconButton(
                                    onClick = { vm.removeCloudAccount(acc.effectiveAccountId()) },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.DeleteOutline,
                                        contentDescription = "Remove ${acc.accountDisplayTitle()}",
                                        tint = GdsColors.TextMuted,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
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
                    OutlinedButton(
                        onClick = { vm.applyFolderScopeUpdate() },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, GdsColors.Border),
                    ) {
                        Text("Save", fontSize = 12.sp, color = GdsColors.TextPrimary)
                    }
                }
                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = GdsColors.Border)
                Spacer(Modifier.height(10.dp))
                Text("Add / Connect Another Cloud Source", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
            } else {
                Text(
                    text = "Choose Google Drive, Dropbox, OneDrive, or WebDAV/Nextcloud — or scan your Kindle QR below.",
                    fontSize = 12.sp,
                    color = GdsColors.TextMuted,
                )
                Spacer(Modifier.height(10.dp))
            }

            // Provider Switcher Tabs
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
                        color = if (selected) GdsColors.Accent else GdsColors.CardAlt,
                        border = BorderStroke(1.dp, if (selected) GdsColors.Accent else GdsColors.Border),
                        onClick = { vm.updateOAuthInputs(selectedLoginProvider = prov) },
                    ) {
                        Text(
                            text = label,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (selected) Color.White else GdsColors.TextPrimary,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            modifier = Modifier.padding(vertical = 9.dp).fillMaxWidth(),
                        )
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
                        GoogleGIcon(modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "Log in with Google",
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                        )
                    }
                }

                CloudProvider.DROPBOX -> {
                    Text(
                        text = "Connect Dropbox using OAuth PKCE (no client secret needed). In Dropbox App Console, allow redirect URI: http://127.0.0.1",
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
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = { vm.prepareOAuthConsentUrl(CloudProvider.DROPBOX)?.let(onLaunchOAuthUrl) },
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Sign in with Dropbox", fontWeight = FontWeight.Bold)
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
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = { vm.finishManualOAuth() },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, GdsColors.Border),
                    ) {
                        Text("Complete Dropbox Sign-In", fontSize = 12.sp, color = GdsColors.TextPrimary)
                    }
                }

                CloudProvider.ONEDRIVE -> {
                    Text(
                        text = "Connect OneDrive with Microsoft Entra PKCE (Mobile & desktop redirect URI: http://127.0.0.1).",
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
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = { vm.prepareOAuthConsentUrl(CloudProvider.ONEDRIVE)?.let(onLaunchOAuthUrl) },
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Sign in with OneDrive", fontWeight = FontWeight.Bold)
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
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = { vm.finishManualOAuth() },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, GdsColors.Border),
                    ) {
                        Text("Complete OneDrive Sign-In", fontSize = 12.sp, color = GdsColors.TextPrimary)
                    }
                }

                CloudProvider.WEBDAV -> {
                    var selectedPresetId by rememberSaveable { mutableStateOf("") }
                    val selectedPreset = CloudProviders.WEBDAV_PRESETS.firstOrNull { it.id == selectedPresetId }
                    Text(
                        text = "Connect Nextcloud, Synology NAS, Koofr, pCloud, or custom WebDAV / rclone servers (note: Apple iCloud Drive has no open API — use Open Local Audio or an rclone bridge).",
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
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                shape = RoundedCornerShape(10.dp),
                                color = if (active) GdsColors.Accent else GdsColors.CardAlt,
                                border = BorderStroke(1.dp, if (active) GdsColors.Accent else GdsColors.Border),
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
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (active) Color.White else GdsColors.TextPrimary,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
                                )
                            }
                        }
                    }
                    if (selectedPreset != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = selectedPreset.note,
                            fontSize = 11.sp,
                            color = GdsColors.BlueBadgeText,
                        )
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
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = { vm.connectWebDav(profileName = webdavProfileInput) },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Test & Connect WebDAV", fontWeight = FontWeight.Bold)
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onPickLocalAudio,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, GdsColors.Border),
            ) {
                Icon(Icons.Default.AudioFile, contentDescription = null, tint = GdsColors.Accent, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text("Or Play File from Phone Storage", fontSize = 12.sp, color = GdsColors.TextPrimary)
            }
        }

        // Kindle Wi-Fi Linking Card
        GdsCard(
            borderColor = if (ui.pendingKindleSetupLan != null) GdsColors.Accent else GdsColors.Border,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Link Kindle (Wi-Fi + QR)", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                if (ui.lastKindlePushedHost != null || ui.lan != null) {
                    StatusBadge(
                        text = "Kindle Linked",
                        textColor = GdsColors.GreenText,
                        bgColor = GdsColors.GreenBg,
                        borderColor = GdsColors.GreenBorder,
                    )
                } else if (ui.pendingKindleSetupLan != null) {
                    StatusBadge(
                        text = "Kindle Queued",
                        textColor = GdsColors.Accent,
                        bgColor = GdsColors.AccentSoft,
                        borderColor = GdsColors.Accent,
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "On Kindle open Tools → Google Drive Stream → Phone Player & Sync (or Link Phone & Cloud), then scan the QR code.",
                fontSize = 12.sp,
                color = GdsColors.TextMuted,
            )
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onScanQr,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isSignedIn) GdsColors.GreenStrong else GdsColors.Accent,
                ),
            ) {
                Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (isSignedIn) "Scan Kindle QR to Link (${ui.creds?.providerDisplayName()})" else "Scan Kindle QR to Link & Sign In",
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
            }
            ui.lastKindlePushedHost?.let { host ->
                Spacer(Modifier.height(6.dp))
                Text("Sent ${ui.creds?.providerDisplayName() ?: "cloud"} credentials to Kindle at $host.", fontSize = 12.sp, color = GdsColors.GreenText)
            }
            ui.pendingKindleSetupLan?.let { pending ->
                Spacer(Modifier.height(6.dp))
                Text("Queued Kindle at ${pending.baseUrl} — will finish linking as soon as sign-in completes.", fontSize = 12.sp, color = GdsColors.Accent)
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

        // Appearance Theme Card
        GdsCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Default.Palette, contentDescription = null, tint = GdsColors.Accent, modifier = Modifier.size(18.dp))
                Text("Appearance", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = GdsColors.TextPrimary)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Choose Dark, true-black AMOLED, Light, or follow System theme",
                fontSize = 12.sp,
                color = GdsColors.TextMuted,
            )
            Spacer(Modifier.height(10.dp))
            val curTheme = ThemeMode.fromId(ui.prefs.themeMode)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ThemeMode.entries.forEach { mode ->
                    val selected = curTheme == mode
                    Surface(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) GdsColors.Accent else GdsColors.CardAlt,
                        border = BorderStroke(1.dp, if (selected) GdsColors.Accent else GdsColors.Border),
                        onClick = { vm.setThemeMode(mode) },
                    ) {
                        Text(
                            text = mode.label,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                            color = if (selected) Color.White else GdsColors.TextPrimary,
                            modifier = Modifier.padding(vertical = 12.dp).fillMaxWidth(),
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        // Playback & Sync Preferences Card
        GdsCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Default.Tune, contentDescription = null, tint = GdsColors.Accent, modifier = Modifier.size(18.dp))
                Text("Playback & Sync Preferences", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = GdsColors.TextPrimary)
            }
            Spacer(Modifier.height(4.dp))
            Text(ui.syncStatusText, fontSize = 12.sp, color = GdsColors.TextMuted)
            Spacer(Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { vm.syncAll(interactive = true) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text("Sync Now")
                }
                OutlinedButton(
                    onClick = onExportBookmarks,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, GdsColors.Border),
                ) {
                    Text("Export .md", color = GdsColors.TextPrimary)
                }
            }
            Spacer(Modifier.height(14.dp))
            Text("Skip Forward / Back Step", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(15, 30, 45, 60).forEach { sec ->
                    val selected = ui.prefs.skipSeconds == sec
                    Surface(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp),
                        color = if (selected) GdsColors.Accent else GdsColors.CardAlt,
                        border = BorderStroke(1.dp, if (selected) GdsColors.Accent else GdsColors.Border),
                        onClick = { vm.setSkipSeconds(sec) },
                    ) {
                        Text(
                            text = "${sec}s",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (selected) Color.White else GdsColors.TextPrimary,
                            modifier = Modifier.padding(vertical = 8.dp).fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Smart rewind after pauses (≥ 30s)", fontSize = 13.sp)
                Switch(
                    checked = ui.prefs.smartRewind,
                    onCheckedChange = { vm.setSmartRewind(it) },
                )
            }
            Spacer(Modifier.height(10.dp))
            Text("Voice / Volume Boost", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0, 3, 6, 9, 12).forEach { db ->
                    val selected = ui.prefs.boostDb == db
                    Surface(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp),
                        color = if (selected) GdsColors.Accent else GdsColors.CardAlt,
                        border = BorderStroke(1.dp, if (selected) GdsColors.Accent else GdsColors.Border),
                        onClick = { vm.setBoostDb(db) },
                    ) {
                        Text(
                            text = if (db == 0) "Off" else "+${db}dB",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (selected) Color.White else GdsColors.TextPrimary,
                            modifier = Modifier.padding(vertical = 8.dp).fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Skip silent pauses", fontSize = 13.sp)
                    Text("Trims long silences between sentences automatically", fontSize = 11.sp, color = GdsColors.TextMuted)
                }
                Switch(
                    checked = ui.prefs.skipSilence,
                    onCheckedChange = { vm.setSkipSilence(it) },
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Auto-fetch missing book covers", fontSize = 13.sp, color = GdsColors.TextPrimary)
                    Text("Uses free iTunes & Open Library lookups when no cover is embedded", fontSize = 11.sp, color = GdsColors.TextMuted)
                }
                Switch(
                    checked = ui.prefs.autoFetchCovers,
                    onCheckedChange = { vm.setAutoFetchCovers(it) },
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Shake to extend sleep timer (+5 min)", fontSize = 13.sp, color = GdsColors.TextPrimary)
                    Text("Shake phone gently while a sleep timer is running", fontSize = 11.sp, color = GdsColors.TextMuted)
                }
                Switch(
                    checked = ui.prefs.shakeToExtendSleep,
                    onCheckedChange = { vm.setShakeToExtendSleep(it) },
                )
            }
        }

        GdsCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Default.DownloadForOffline, contentDescription = null, tint = GdsColors.Accent, modifier = Modifier.size(18.dp))
                        Text("Offline Downloads & Covers", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = GdsColors.TextPrimary)
                    }
                    val count = ui.offlineState.books.size
                    val bytesStr = com.gdrivestream.audio.data.NaturalSort.formatBytes(ui.offlineState.totalStorageBytes)
                    Text(
                        text = if (count == 0) "No offline audiobooks saved yet." else "$count book(s) · $bytesStr stored locally",
                        fontSize = 12.sp,
                        color = GdsColors.TextMuted,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Download on Wi-Fi only", fontSize = 13.sp)
                Switch(
                    checked = ui.prefs.offlineWifiOnly,
                    onCheckedChange = { vm.setOfflineWifiOnly(it) },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Auto-delete offline files when marked Done", fontSize = 13.sp, modifier = Modifier.weight(1f))
                Switch(
                    checked = ui.prefs.autoDeleteOfflineOnFinish,
                    onCheckedChange = { vm.setAutoDeleteOfflineOnFinish(it) },
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { vm.clearAllOfflineBooks() },
                    modifier = Modifier.weight(1f),
                    enabled = ui.offlineState.books.isNotEmpty(),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, GdsColors.Border),
                ) {
                    Text("Clear Downloads", fontSize = 12.sp, color = GdsColors.TextPrimary)
                }
                OutlinedButton(
                    onClick = { vm.clearCoverCache() },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, GdsColors.Border),
                ) {
                    Text("Clear Cover Cache", fontSize = 12.sp, color = GdsColors.TextPrimary)
                }
            }
        }

        // Advanced / Own OAuth Client / Classic Setup (collapsed cleanly for normal end users)
        GdsCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Advanced / Custom OAuth", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                OutlinedButton(
                    onClick = { showAdvancedOptions = !showAdvancedOptions },
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, GdsColors.Border),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(if (showAdvancedOptions) "Hide" else "Show", fontSize = 11.sp, color = GdsColors.TextPrimary)
                }
            }
            if (showAdvancedOptions) {
                Spacer(Modifier.height(10.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        "native_google" to "Device Picker",
                        "oauth" to "Browser OAuth",
                        "api_key" to "API Key",
                    ).forEach { (mode, label) ->
                        val active = ui.authModeTab == mode
                        Surface(
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp),
                            color = if (active) GdsColors.Accent else GdsColors.CardAlt,
                            border = BorderStroke(1.dp, if (active) GdsColors.Accent else GdsColors.Border),
                            onClick = { vm.updateOAuthInputs(authModeTab = mode) },
                        ) {
                            Text(
                                text = label,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (active) Color.White else GdsColors.TextPrimary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(vertical = 8.dp).fillMaxWidth(),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))

                when (ui.authModeTab) {
                    "native_google" -> {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = GdsColors.CardAlt,
                            border = BorderStroke(1.dp, GdsColors.Border),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "Publisher / Custom Web Client Config",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    color = GdsColors.BlueBadgeText,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "APK SHA-1: ${ui.apkSha1}",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp,
                                        color = GdsColors.TextPrimary,
                                        modifier = Modifier.weight(1f),
                                    )
                                    IconButton(onClick = {
                                        clipboard.setText(AnnotatedString(ui.apkSha1))
                                        vm.showBanner("Copied APK SHA-1 fingerprint.")
                                    }) {
                                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy SHA-1", tint = GdsColors.Accent, modifier = Modifier.size(16.dp))
                                    }
                                }
                                OutlinedButton(
                                    onClick = onPickAuthJson,
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, GdsColors.Border),
                                ) {
                                    Text("Import client_secret_*.json / gdrivestream_auth.json", fontSize = 11.sp, color = GdsColors.TextPrimary)
                                }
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
                        OutlinedButton(
                            onClick = onPickAuthJson,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, GdsColors.Border),
                        ) {
                            Text("Load Desktop client_secret_*.json / gdrivestream_auth.json", fontSize = 12.sp, color = GdsColors.TextPrimary)
                        }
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
                            Text("Log in via Browser (Desktop OAuth)", fontWeight = FontWeight.Bold)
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
                        OutlinedButton(
                            onClick = { vm.finishManualOAuth() },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, GdsColors.Border),
                        ) {
                            Text("Complete Manual Sign-In", fontSize = 12.sp, color = GdsColors.TextPrimary)
                        }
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
                            Text("Connect Shared Folder", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // On-Device Self-Diagnostics (Tier 1 Companion)
        var diagReport by remember { mutableStateOf<String?>(null) }
        var diagChecks by remember { mutableStateOf(emptyList<PlayerControllerViewModel.DiagnosticCheck>()) }
        var copiedDiag by remember { mutableStateOf(false) }
        val diagClipboard = LocalClipboardManager.current
        GdsCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Default.BugReport, contentDescription = null, tint = GdsColors.Accent, modifier = Modifier.size(18.dp))
                Text("On-Device Self-Diagnostics (Tier 1)", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = GdsColors.TextPrimary)
            }
            Text(
                text = "Runs software readiness checks (cloud auth, Kindle LAN link, offline storage, notification permission, audio effects & cover lookup). Reports never include tokens or keys.",
                fontSize = 11.sp,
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
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text("Run Self-Check", fontWeight = FontWeight.Bold)
                }
                if (diagReport != null) {
                    OutlinedButton(
                        onClick = {
                            diagClipboard.setText(AnnotatedString(diagReport!!))
                            copiedDiag = true
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, GdsColors.Border),
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy diagnostics report", modifier = Modifier.size(16.dp), tint = GdsColors.TextPrimary)
                        Spacer(Modifier.width(6.dp))
                        Text(if (copiedDiag) "Copied!" else "Copy Report", fontSize = 12.sp, color = GdsColors.TextPrimary)
                    }
                }
            }
            if (diagChecks.isNotEmpty()) {
                val okCount = diagChecks.count { it.ok }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "$okCount / ${diagChecks.size} checks ready",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (okCount == diagChecks.size) GdsColors.Green else GdsColors.StreakGold,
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
                            Text(check.label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = GdsColors.TextPrimary)
                            Text(check.detail, fontSize = 11.sp, color = GdsColors.TextMuted)
                        }
                    }
                }
            }
        }
    }
}
