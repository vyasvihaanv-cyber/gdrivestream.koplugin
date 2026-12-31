package com.gdrivestream.audio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gdrivestream.audio.model.CloudProvider

/**
 * Grounded, editorial welcome screen free of decorative badge icons or boxed clutter.
 */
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
            .padding(horizontal = 6.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spacer(Modifier.height(10.dp))

        Text(
            text = "Listen Anywhere",
            fontWeight = FontWeight.Bold,
            fontSize = 26.sp,
            letterSpacing = (-0.5).sp,
            color = GdsColors.TextPrimary,
        )
        Text(
            text = "Stream audiobooks directly from your cloud storage and pick up on your Kindle without losing your place.",
            color = GdsColors.TextMuted,
            fontSize = 14.sp,
            lineHeight = 20.sp,
        )

        ui.pendingKindleSetupLan?.let { pendingLan ->
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = GdsColors.CardAlt,
                border = if (GdsColors.isAmoled) BorderStroke(0.75.dp, GdsColors.Accent) else null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "Kindle paired (${pendingLan.baseUrl})",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        color = GdsColors.Accent,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "Sign in below and your cloud credentials will sync straight to your Kindle.",
                        fontSize = 12.sp,
                        color = GdsColors.TextMuted,
                        lineHeight = 17.sp,
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        // Primary Google Drive CTA
        val googleInteract = remember { MutableInteractionSource() }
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
            interactionSource = googleInteract,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .pressDetent(googleInteract, pressedScale = 0.985f),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = GdsColors.LightButtonBg,
                contentColor = GdsColors.LightButtonContent,
            ),
            contentPadding = PaddingValues(horizontal = 16.dp),
        ) {
            GoogleGIcon(modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text("Continue with Google", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        }

        // Secondary Cloud Storage Options
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val dbInteract = remember { MutableInteractionSource() }
            Surface(
                onClick = {
                    vm.updateOAuthInputs(selectedLoginProvider = CloudProvider.DROPBOX)
                    if (ui.dropboxAppKeyInput.isNotBlank()) {
                        vm.prepareOAuthConsentUrl(CloudProvider.DROPBOX)?.let(onLaunchOAuthUrl)
                    } else {
                        vm.openSettings()
                    }
                },
                interactionSource = dbInteract,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .pressDetent(dbInteract, pressedScale = 0.96f),
                shape = RoundedCornerShape(12.dp),
                color = GdsColors.CardAlt,
                border = if (GdsColors.isAmoled) BorderStroke(0.75.dp, GdsColors.Border) else null,
            ) {
                Row(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DropboxBrandIcon(modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Dropbox", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = GdsColors.TextPrimary, maxLines = 1)
                }
            }

            val odInteract = remember { MutableInteractionSource() }
            Surface(
                onClick = {
                    vm.updateOAuthInputs(selectedLoginProvider = CloudProvider.ONEDRIVE)
                    if (ui.onedriveClientIdInput.isNotBlank()) {
                        vm.prepareOAuthConsentUrl(CloudProvider.ONEDRIVE)?.let(onLaunchOAuthUrl)
                    } else {
                        vm.openSettings()
                    }
                },
                interactionSource = odInteract,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .pressDetent(odInteract, pressedScale = 0.96f),
                shape = RoundedCornerShape(12.dp),
                color = GdsColors.CardAlt,
                border = if (GdsColors.isAmoled) BorderStroke(0.75.dp, GdsColors.Border) else null,
            ) {
                Row(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OneDriveBrandIcon(modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("OneDrive", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = GdsColors.TextPrimary, maxLines = 1)
                }
            }

            val wdInteract = remember { MutableInteractionSource() }
            Surface(
                onClick = {
                    vm.updateOAuthInputs(selectedLoginProvider = CloudProvider.WEBDAV)
                    vm.openSettings()
                },
                interactionSource = wdInteract,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .pressDetent(wdInteract, pressedScale = 0.96f),
                shape = RoundedCornerShape(12.dp),
                color = GdsColors.CardAlt,
                border = if (GdsColors.isAmoled) BorderStroke(0.75.dp, GdsColors.Border) else null,
            ) {
                Row(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WebDavBrandIcon(modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("WebDAV", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = GdsColors.TextPrimary, maxLines = 1)
                }
            }
        }

        // Scan Kindle QR Code
        val qrInteract = remember { MutableInteractionSource() }
        Surface(
            onClick = onScanQr,
            interactionSource = qrInteract,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .pressDetent(qrInteract, pressedScale = 0.985f),
            shape = RoundedCornerShape(12.dp),
            color = GdsColors.Card,
            border = if (GdsColors.isAmoled) BorderStroke(0.75.dp, GdsColors.Border) else null,
        ) {
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Default.QrCodeScanner,
                    contentDescription = null,
                    tint = GdsColors.Accent,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Scan Kindle QR Code",
                    color = GdsColors.TextPrimary,
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                )
            }
        }

        Spacer(Modifier.height(4.dp))

        Text(
            text = "Or play a local audiobook directly on your phone:",
            fontSize = 12.sp,
            color = GdsColors.TextMuted,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            TextButton(onClick = onPickLocalAudio) {
                Icon(Icons.Default.AudioFile, contentDescription = null, tint = GdsColors.Accent, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Play Local File", fontSize = 13.sp, color = GdsColors.TextPrimary)
            }
            TextButton(onClick = { vm.openSettings() }) {
                Icon(Icons.Default.Settings, contentDescription = null, tint = GdsColors.TextMuted, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Advanced Setup", fontSize = 13.sp, color = GdsColors.TextMuted)
            }
        }
    }
}
