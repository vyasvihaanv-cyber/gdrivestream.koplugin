package com.gdrivestream.audio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun SettingsScreen(
    ui: MainUiState,
    vm: PlayerControllerViewModel,
    onScanQr: () -> Unit,
    onPickAuthJson: () -> Unit,
    onLaunchOAuthUrl: (String) -> Unit,
    onExportBookmarks: () -> Unit,
) {
    val scroll = rememberScrollState()
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        GdsCard {
            Text("Sync & Playback Preferences", fontWeight = FontWeight.Bold, fontSize = 17.sp)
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
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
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

        GdsCard {
            Text("Pair With Kindle / Google Drive", fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Fastest: on Kindle open Tools → Google Drive Stream → Phone Player & Sync, then scan either QR code.",
                fontSize = 12.sp,
                color = GdsColors.TextMuted,
            )
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onScanQr,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
            ) {
                Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Scan Kindle QR Code", fontWeight = FontWeight.Bold)
            }

            Spacer(Modifier.height(12.dp))
            Text("Or Enter Kindle Companion URL (same Wi-Fi)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = ui.lanUrlInput,
                    onValueChange = { vm.updateOAuthInputs(lanUrl = it) },
                    placeholder = { Text("http://192.168.1.42:8776/?pin=123456", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = { vm.pairFromUrlInput() }, shape = RoundedCornerShape(10.dp)) {
                    Text("Pair")
                }
            }

            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = onPickAuthJson,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, GdsColors.Border),
            ) {
                Text("Import gdrivestream_auth.json / client_secret.json", fontSize = 12.sp, color = GdsColors.TextPrimary)
            }

            Spacer(Modifier.height(14.dp))
            HorizontalDivider(color = GdsColors.Border)
            Spacer(Modifier.height(10.dp))

            Text("Direct Google OAuth Sign-In", fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = ui.clientIdInput,
                onValueChange = { vm.updateOAuthInputs(clientId = it) },
                label = { Text("Google OAuth Client ID") },
                placeholder = { Text("xxxx.apps.googleusercontent.com") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = ui.clientSecretInput,
                onValueChange = { vm.updateOAuthInputs(clientSecret = it) },
                label = { Text("OAuth Client Secret (if any)") },
                placeholder = { Text("GOCSPX-...") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        vm.prepareOAuthConsentUrl()?.let(onLaunchOAuthUrl)
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text("1. Google Sign-In", fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = { vm.finishManualOAuth() },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, GdsColors.Border),
                ) {
                    Text("2. Complete Sign-In", fontSize = 12.sp, color = GdsColors.TextPrimary)
                }
            }
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = ui.callbackUrlInput,
                onValueChange = { vm.updateOAuthInputs(callbackUrl = it) },
                label = { Text("Fallback Redirected URL (only if auto-capture didn't trigger)") },
                placeholder = { Text("http://127.0.0.1:.../callback?code=...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(14.dp))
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
