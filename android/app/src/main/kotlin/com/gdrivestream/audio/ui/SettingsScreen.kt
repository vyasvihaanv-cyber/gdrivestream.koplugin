package com.gdrivestream.audio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.QrCodeScanner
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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
    var showAdvancedOptions by remember(ui.webClientIdInput, ui.hasBuiltInPublisherClient) {
        mutableStateOf(!ui.hasBuiltInPublisherClient && ui.webClientIdInput.isBlank())
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // STEP 1: Consumer-First Google Sign-In
        GdsCard(
            borderColor = if (isSignedIn) Color(0xFF1E4D2B) else GdsColors.Accent,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Step 1 · Google Sign-In", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                StatusBadge(
                    text = if (isSignedIn) "Signed In" else "Required",
                    textColor = if (isSignedIn) GdsColors.GreenText else GdsColors.WarnText,
                    bgColor = if (isSignedIn) GdsColors.GreenBg else GdsColors.WarnBg,
                    borderColor = if (isSignedIn) Color(0xFF1E4D2B) else Color(0xFF5C4312),
                )
            }
            Spacer(Modifier.height(6.dp))

            if (isSignedIn) {
                val c = ui.creds!!
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, tint = GdsColors.GreenText, modifier = Modifier.size(18.dp))
                    Text(
                        text = if (c.authMode == "api_key") "Connected via Shared Folder API Key"
                        else "Signed in with Google (${c.rootFolderName})",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = GdsColors.GreenText,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = ui.folderUrlInput,
                        onValueChange = { vm.updateOAuthInputs(folderUrl = it) },
                        label = { Text("Drive Root Folder (root or URL)") },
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
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { vm.selectTab(MainTab.LIBRARY) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("Browse Drive", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { vm.clearCredentials() },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, GdsColors.Danger),
                    ) {
                        Text("Sign Out", fontSize = 12.sp, color = GdsColors.DangerText)
                    }
                }
            } else {
                Text(
                    text = "Log in with Google OR scan your Kindle QR right away below — either order links both devices.",
                    fontSize = 12.sp,
                    color = GdsColors.TextMuted,
                )
                Spacer(Modifier.height(12.dp))

                // Clean Google-styled Native Account Picker Button
                Button(
                    onClick = {
                        if (ui.webClientIdInput.isBlank()) {
                            showAdvancedOptions = true
                            vm.showBanner("Enter a Web Client ID once under Advanced Setup (or bake GDS_WEB_CLIENT_ID in the build).", isError = true)
                        } else {
                            onNativeGoogleSignIn()
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFF3F4F6),
                        contentColor = Color(0xFF111318),
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Default.AccountCircle,
                        contentDescription = null,
                        tint = Color(0xFF1A73E8),
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "Log in with Google",
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                    )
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
                    Text("Or Play File from Phone / Drive App (No Sign-In)", fontSize = 12.sp, color = GdsColors.TextPrimary)
                }
            }
        }

        // STEP 2: Give Kindle Drive Access via QR
        GdsCard(
            borderColor = if ((isSignedIn && ui.lastKindlePushedHost == null) || ui.pendingKindleSetupLan != null) GdsColors.Accent else GdsColors.Border,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Step 2 · Link Your Kindle (QR)", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                if (ui.lastKindlePushedHost != null) {
                    StatusBadge(
                        text = "Kindle Linked",
                        textColor = GdsColors.GreenText,
                        bgColor = GdsColors.GreenBg,
                        borderColor = Color(0xFF1E4D2B),
                    )
                } else if (ui.pendingKindleSetupLan != null) {
                    StatusBadge(
                        text = "Kindle Queued",
                        textColor = GdsColors.Accent,
                        bgColor = Color(0xFF1A2540),
                        borderColor = GdsColors.Accent,
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "On Kindle open Tools → Google Drive Stream → Phone Player & Sync (or Link Phone & Google Drive), then scan the QR code below.",
                fontSize = 12.sp,
                color = GdsColors.TextMuted,
            )
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onScanQr,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isSignedIn) Color(0xFF16A34A) else GdsColors.Accent,
                ),
            ) {
                Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (isSignedIn) "Scan Kindle QR to Give Drive Access" else "Scan Kindle QR to Link & Sign In",
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
            }
            ui.lastKindlePushedHost?.let { host ->
                Spacer(Modifier.height(6.dp))
                Text("Sent Drive credentials to Kindle at $host.", fontSize = 12.sp, color = GdsColors.GreenText)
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

        // Preferences & Sync Card
        GdsCard {
            Text("Sync & Playback Preferences", fontWeight = FontWeight.Bold, fontSize = 16.sp)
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
            Spacer(Modifier.height(12.dp))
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
        }

        // Advanced / Own OAuth Client / Classic Setup (collapsed cleanly for normal end users)
        GdsCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Advanced / Custom OAuth & Classic Setup", fontWeight = FontWeight.Bold, fontSize = 14.sp)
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

                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = GdsColors.Border)
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = { vm.clearCredentials() },
                    colors = ButtonDefaults.buttonColors(containerColor = GdsColors.DangerBg),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text("Clear Phone Credentials", color = GdsColors.DangerText, fontSize = 12.sp)
                }
            }
        }
    }
}
