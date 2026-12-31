package com.gdrivestream.audio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gdrivestream.audio.model.CloudProvider

@Composable
fun WelcomeConnectScreen(
    ui: MainUiState,
    vm: PlayerControllerViewModel,
    onNativeGoogleSignIn: () -> Unit,
    onLaunchOAuthUrl: (String) -> Unit,
    onScanQr: () -> Unit,
    onPickLocalAudio: () -> Unit,
) {
    val scroll = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(10.dp))

        Box(
            modifier = Modifier
                .size(84.dp)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(listOf(GdsColors.WelcomeIconStart, GdsColors.WelcomeIconEnd))
                )
                .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Default.Headphones,
                contentDescription = "GDriveStream Audio",
                tint = Color.White,
                modifier = Modifier.size(40.dp),
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 12.dp),
        ) {
            Text(
                text = "Listen Anywhere",
                fontSize = 24.sp,
                fontWeight = FontWeight.ExtraBold,
                color = GdsColors.TextPrimary,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Stream audiobooks from Google Drive, Dropbox, OneDrive, or WebDAV and stay synced seamlessly with your Kindle.",
                fontSize = 14.sp,
                color = GdsColors.TextMuted,
                textAlign = TextAlign.Center,
                lineHeight = 20.sp,
            )
        }

        ui.pendingKindleSetupLan?.let { pending ->
            GdsCard(borderColor = GdsColors.Accent, containerColor = GdsColors.AccentSoft) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.QrCodeScanner,
                        contentDescription = null,
                        tint = GdsColors.Accent,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Kindle Ready to Link",
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            color = GdsColors.TextPrimary,
                        )
                        Text(
                            text = "Found at ${pending.baseUrl}. Connect any cloud service below and your Kindle will link automatically.",
                            fontSize = 12.sp,
                            color = GdsColors.BlueBadgeText,
                        )
                    }
                }
            }
        }

        GdsCard {
            Button(
                onClick = {
                    if (ui.webClientIdInput.isBlank()) {
                        vm.updateOAuthInputs(selectedLoginProvider = CloudProvider.GDRIVE)
                        vm.openSettings()
                        vm.showBanner("Enter a Web Client ID once under Advanced Setup.", isError = true)
                    } else {
                        onNativeGoogleSignIn()
                    }
                },
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(14.dp),
                border = if (GdsColors.isLight) BorderStroke(1.dp, GdsColors.BorderBright) else null,
                colors = ButtonDefaults.buttonColors(
                    containerColor = GdsColors.LightButtonBg,
                    contentColor = GdsColors.LightButtonContent,
                ),
            ) {
                GoogleGIcon(modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Text(
                    text = "Log in with Google",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                )
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    modifier = Modifier.weight(1f).height(50.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = GdsColors.CardAlt,
                    border = BorderStroke(1.dp, GdsColors.BorderBright),
                    onClick = {
                        vm.updateOAuthInputs(selectedLoginProvider = CloudProvider.DROPBOX)
                        if (ui.dropboxAppKeyInput.isNotBlank()) {
                            vm.prepareOAuthConsentUrl(CloudProvider.DROPBOX)?.let(onLaunchOAuthUrl)
                        } else {
                            vm.openSettings()
                        }
                    },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxSize().padding(horizontal = 6.dp),
                    ) {
                        DropboxBrandIcon(modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Dropbox",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = GdsColors.TextPrimary,
                            maxLines = 1,
                        )
                    }
                }
                Surface(
                    modifier = Modifier.weight(1f).height(50.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = GdsColors.CardAlt,
                    border = BorderStroke(1.dp, GdsColors.BorderBright),
                    onClick = {
                        vm.updateOAuthInputs(selectedLoginProvider = CloudProvider.ONEDRIVE)
                        if (ui.onedriveClientIdInput.isNotBlank()) {
                            vm.prepareOAuthConsentUrl(CloudProvider.ONEDRIVE)?.let(onLaunchOAuthUrl)
                        } else {
                            vm.openSettings()
                        }
                    },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxSize().padding(horizontal = 6.dp),
                    ) {
                        OneDriveBrandIcon(modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "OneDrive",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = GdsColors.TextPrimary,
                            maxLines = 1,
                        )
                    }
                }
                Surface(
                    modifier = Modifier.weight(1f).height(50.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = GdsColors.CardAlt,
                    border = BorderStroke(1.dp, GdsColors.BorderBright),
                    onClick = {
                        vm.updateOAuthInputs(selectedLoginProvider = CloudProvider.WEBDAV)
                        vm.openSettings()
                    },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxSize().padding(horizontal = 6.dp),
                    ) {
                        WebDavBrandIcon(modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "WebDAV",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = GdsColors.TextPrimary,
                            maxLines = 1,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            OutlinedButton(
                onClick = onScanQr,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, GdsColors.Accent),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = GdsColors.AccentSoft,
                    contentColor = GdsColors.TextPrimary,
                ),
            ) {
                Icon(
                    imageVector = Icons.Default.QrCodeScanner,
                    contentDescription = null,
                    tint = GdsColors.Accent,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "Scan Kindle QR Code",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                )
            }

            Spacer(Modifier.height(8.dp))
            Text(
                text = "Already running the Kindle plugin? Open Phone Player & Sync (or Link Phone) on Kindle and scan its QR — your phone and Kindle link in one flow.",
                fontSize = 12.sp,
                color = GdsColors.TextMuted,
                lineHeight = 17.sp,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onPickLocalAudio,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, GdsColors.Border),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
            ) {
                Icon(Icons.Default.AudioFile, contentDescription = null, tint = GdsColors.Accent, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Play Local File", fontSize = 12.sp, color = GdsColors.TextPrimary, maxLines = 1)
            }
            OutlinedButton(
                onClick = { vm.openSettings() },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, GdsColors.Border),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
            ) {
                Icon(Icons.Default.Settings, contentDescription = null, tint = GdsColors.TextMuted, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Advanced Setup", fontSize = 12.sp, color = GdsColors.TextPrimary, maxLines = 1)
            }
        }
    }
}
