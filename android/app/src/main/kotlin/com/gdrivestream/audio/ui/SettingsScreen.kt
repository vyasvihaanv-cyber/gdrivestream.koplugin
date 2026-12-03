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
    onLaunchOAuthUrl: (String) -> Unit,
    onExportBookmarks: () -> Unit,
) {
    val scroll = rememberScrollState()
    val clipboard = LocalClipboardManager.current
    val isSignedIn = ui.creds?.hasValidAuth() == true
    var showClassicOptions by remember { mutableStateOf(false) }
    var showNativeSetupDetails by remember(ui.webClientIdInput) {
        mutableStateOf(ui.webClientIdInput.isBlank())
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // STEP 1: Log in with Google on Phone (Native Account Picker primary + Desktop Browser / API Key)
        GdsCard(
            borderColor = if (isSignedIn) Color(0xFF1E4D2B) else GdsColors.Accent,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Step 1 · Google Sign-In (Phone)", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                StatusBadge(
                    text = if (isSignedIn) "Signed In" else "Action Needed",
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
                    text = "Sign in to Google Drive on your phone first, then scan the QR code on your Kindle in Step 2 to grant your Kindle access.",
                    fontSize = 12.sp,
                    color = GdsColors.TextMuted,
                )
                Spacer(Modifier.height(10.dp))

                // 3-mode selector: Device Google Account Picker / Browser OAuth / API Key
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        "native_google" to "Device Accounts",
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
                Spacer(Modifier.height(12.dp))

                when (ui.authModeTab) {
                    "native_google" -> {
                        // Google-styled native account-picker CTA (just like big apps)
                        Button(
                            onClick = {
                                if (ui.webClientIdInput.isBlank()) {
                                    showNativeSetupDetails = true
                                    vm.showBanner("Enter your Web Client ID once below (or load Web client_secret_*.json).", isError = true)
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
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (ui.webClientIdInput.isNotBlank()) "Opens Android's Google account sheet"
                                else "One-time Web + Android OAuth setup needed",
                                fontSize = 11.sp,
                                color = GdsColors.TextMuted,
                            )
                            OutlinedButton(
                                onClick = { showNativeSetupDetails = !showNativeSetupDetails },
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, GdsColors.Border),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text(if (showNativeSetupDetails) "Hide Setup" else "OAuth Setup", fontSize = 11.sp, color = GdsColors.TextPrimary)
                            }
                        }

                        if (showNativeSetupDetails) {
                            Spacer(Modifier.height(8.dp))
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = GdsColors.CardAlt,
                                border = BorderStroke(1.dp, GdsColors.Border),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = "Google Cloud Console (One-Time Setup)",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        color = GdsColors.BlueBadgeText,
                                    )
                                    Text(
                                        text = "1. Create an Android OAuth client for package com.gdrivestream.audio using this SHA-1:\n2. Create a Web Application OAuth client in the same project (for Kindle refresh_token) and load its JSON or paste ID & Secret below.",
                                        fontSize = 11.sp,
                                        color = GdsColors.TextMuted,
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = "SHA-1: ${ui.apkSha1}",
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
                                        Text("Load Web client_secret_*.json", fontSize = 11.sp, color = GdsColors.TextPrimary)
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
                                        value = ui.webClientSecretInput,
                                        onValueChange = { vm.updateOAuthInputs(webClientSecret = it) },
                                        label = { Text("Web OAuth Client Secret") },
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
                    }

                    "oauth" -> {
                        OutlinedButton(
                            onClick = onPickAuthJson,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, GdsColors.Border),
                        ) {
                            Text("Load Desktop client_secret_*.json", fontSize = 12.sp, color = GdsColors.TextPrimary)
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
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = { vm.prepareOAuthConsentUrl()?.let(onLaunchOAuthUrl) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text("Log in via Browser", fontWeight = FontWeight.Bold)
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
                        Spacer(Modifier.height(10.dp))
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

        // STEP 2: Give Kindle Drive Access via QR
        GdsCard(
            borderColor = if (isSignedIn && ui.lastKindlePushedHost == null) GdsColors.Accent else GdsColors.Border,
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
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "On Kindle open Tools → Google Drive Stream → Link via Phone App or Browser (Wi-Fi + QR), tap Show Setup QR, then scan below to give your Kindle Google Drive access.",
                fontSize = 12.sp,
                color = GdsColors.TextMuted,
            )
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onScanQr,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isSignedIn) Color(0xFF16A34A) else GdsColors.CardAlt,
                ),
            ) {
                Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (isSignedIn) "Scan Kindle QR to Give Drive Access" else "Scan Kindle QR (Companion / Classic)",
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
            }
            ui.lastKindlePushedHost?.let { host ->
                Spacer(Modifier.height(6.dp))
                Text("Sent Drive credentials to Kindle at $host.", fontSize = 12.sp, color = GdsColors.GreenText)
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

        // Classic / Fallback Setup Card (Preserves old setup & manual callback)
        GdsCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Classic & Advanced Options", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                OutlinedButton(
                    onClick = { showClassicOptions = !showClassicOptions },
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, GdsColors.Border),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(if (showClassicOptions) "Hide" else "Show", fontSize = 11.sp, color = GdsColors.TextPrimary)
                }
            }
            if (showClassicOptions) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Classic Kindle-first setup, gdrivestream_auth.json import, and manual OAuth redirect fallback remain fully supported.",
                    fontSize = 12.sp,
                    color = GdsColors.TextMuted,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onPickAuthJson,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, GdsColors.Border),
                ) {
                    Text("Import gdrivestream_auth.json / client_secret.json", fontSize = 12.sp, color = GdsColors.TextPrimary)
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
