package com.gdrivestream.audio.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

class MainActivity : ComponentActivity() {
    private val vm: PlayerControllerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()
        handleIncomingIntent(intent)

        setContent {
            GdsTheme {
                val ui by vm.uiState.collectAsState()

                val qrLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
                    val content = result.contents
                    if (!content.isNullOrBlank()) {
                        vm.handleQrOrLink(content)
                    }
                }

                val jsonPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
                    if (uri != null) vm.importAuthJsonUri(uri)
                }

                val localAudioPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenMultipleDocuments()
                ) { uris: List<Uri> ->
                    if (uris.isNotEmpty()) vm.openLocalAudioUris(uris)
                }

                val googleAuthLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartIntentSenderForResult()
                ) { res ->
                    if (res.resultCode == Activity.RESULT_OK && res.data != null) {
                        runCatching {
                            val authResult = Identity.getAuthorizationClient(this@MainActivity)
                                .getAuthorizationResultFromIntent(res.data)
                            vm.handleNativeGoogleAuthResult(
                                serverAuthCode = authResult.serverAuthCode,
                                accessToken = authResult.accessToken,
                            )
                        }.onFailure { e ->
                            vm.showBanner("Google Sign-In failed: ${e.message}", isError = true)
                        }
                    } else {
                        vm.showBanner("Google Sign-In cancelled.", isError = true)
                    }
                }

                fun launchNativeGoogleAccountPicker(webClientId: String) {
                    val req = AuthorizationRequest.builder()
                        .setRequestedScopes(
                            listOf(
                                Scope("https://www.googleapis.com/auth/drive.readonly"),
                                Scope("https://www.googleapis.com/auth/drive.appdata"),
                            )
                        )
                        .requestOfflineAccess(webClientId, true)
                        .build()

                    Identity.getAuthorizationClient(this@MainActivity)
                        .authorize(req)
                        .addOnSuccessListener { result ->
                            if (result.hasResolution()) {
                                val pi = result.pendingIntent
                                if (pi != null) {
                                    googleAuthLauncher.launch(
                                        IntentSenderRequest.Builder(pi.intentSender).build()
                                    )
                                } else {
                                    vm.showBanner("Google Sign-In resolution intent unavailable.", isError = true)
                                }
                            } else {
                                vm.handleNativeGoogleAuthResult(
                                    serverAuthCode = result.serverAuthCode,
                                    accessToken = result.accessToken,
                                )
                            }
                        }
                        .addOnFailureListener { e ->
                            vm.showBanner(
                                "Google account picker error (verify Android Client SHA-1 & Web Client ID): ${e.localizedMessage}",
                                isError = true,
                            )
                        }
                }

                LaunchedEffect(ui.pendingGoogleSignInTrigger) {
                    if (ui.pendingGoogleSignInTrigger > 0 && ui.webClientIdInput.isNotBlank()) {
                        launchNativeGoogleAccountPicker(ui.webClientIdInput.trim())
                    }
                }

                Scaffold(
                    containerColor = GdsColors.Bg,
                    topBar = {
                        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "GDriveStream Audio",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp,
                                    color = GdsColors.TextPrimary,
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    ConnectionPill(ui.lan, ui.creds)
                                    Spacer(Modifier.width(6.dp))
                                    OutlinedButton(
                                        onClick = { vm.syncAll(interactive = true) },
                                        shape = RoundedCornerShape(8.dp),
                                        border = BorderStroke(1.dp, GdsColors.Border),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    ) {
                                        Text(if (ui.isSyncing) "..." else "Sync", fontSize = 12.sp, color = GdsColors.TextPrimary)
                                    }
                                }
                            }
                            HorizontalDivider(
                                modifier = Modifier.padding(top = 10.dp),
                                color = GdsColors.Border,
                            )
                        }
                    },
                    bottomBar = {
                        NavigationBar(containerColor = Color(0xFF111318)) {
                            val itemColors = NavigationBarItemDefaults.colors(
                                selectedIconColor = GdsColors.Accent,
                                selectedTextColor = GdsColors.Accent,
                                unselectedIconColor = GdsColors.TextMuted,
                                unselectedTextColor = GdsColors.TextMuted,
                                indicatorColor = Color(0xFF1A2540),
                            )
                            NavigationBarItem(
                                selected = ui.activeTab == MainTab.PLAYER,
                                onClick = { vm.selectTab(MainTab.PLAYER) },
                                icon = { Icon(Icons.Default.Headphones, contentDescription = null) },
                                label = { Text("Player", fontSize = 11.sp) },
                                colors = itemColors,
                            )
                            NavigationBarItem(
                                selected = ui.activeTab == MainTab.CONTINUE,
                                onClick = { vm.selectTab(MainTab.CONTINUE) },
                                icon = { Icon(Icons.Default.History, contentDescription = null) },
                                label = { Text("Continue", fontSize = 11.sp) },
                                colors = itemColors,
                            )
                            NavigationBarItem(
                                selected = ui.activeTab == MainTab.LIBRARY,
                                onClick = { vm.selectTab(MainTab.LIBRARY) },
                                icon = { Icon(Icons.Default.FolderOpen, contentDescription = null) },
                                label = { Text("Library", fontSize = 11.sp) },
                                colors = itemColors,
                            )
                            NavigationBarItem(
                                selected = ui.activeTab == MainTab.SETTINGS,
                                onClick = { vm.selectTab(MainTab.SETTINGS) },
                                icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                                label = { Text("Sync / Pair", fontSize = 11.sp) },
                                colors = itemColors,
                            )
                        }
                    },
                ) { innerPadding ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .padding(horizontal = 14.dp),
                    ) {
                        ui.banner?.let { b ->
                            BannerBox(b, onDismiss = { vm.dismissBanner() })
                        }
                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            val openLocalPicker = { localAudioPicker.launch(arrayOf("audio/*", "*/*")) }
                            when (ui.activeTab) {
                                MainTab.PLAYER -> PlayerScreen(ui, vm)
                                MainTab.CONTINUE -> ContinueScreen(ui, vm)
                                MainTab.LIBRARY -> LibraryScreen(ui, vm, onPickLocalAudio = openLocalPicker)
                                MainTab.SETTINGS -> SettingsScreen(
                                    ui = ui,
                                    vm = vm,
                                    onNativeGoogleSignIn = {
                                        launchNativeGoogleAccountPicker(ui.webClientIdInput.trim())
                                    },
                                    onScanQr = {
                                        val opts = ScanOptions().apply {
                                            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                            setPrompt("Scan Kindle Setup or Companion QR Code")
                                            setBeepEnabled(false)
                                            setOrientationLocked(false)
                                        }
                                        qrLauncher.launch(opts)
                                    },
                                    onPickAuthJson = {
                                        jsonPicker.launch(arrayOf("application/json", "text/plain", "*/*"))
                                    },
                                    onPickLocalAudio = openLocalPicker,
                                    onLaunchOAuthUrl = { url ->
                                        runCatching {
                                            CustomTabsIntent.Builder().build().launchUrl(this@MainActivity, Uri.parse(url))
                                        }.onFailure {
                                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                        }
                                    },
                                    onExportBookmarks = {
                                        val md = vm.buildBookmarksMarkdownForShare() ?: return@SettingsScreen
                                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/markdown"
                                            putExtra(Intent.EXTRA_SUBJECT, "GDriveStream-Bookmarks.md")
                                            putExtra(Intent.EXTRA_TEXT, md)
                                        }
                                        startActivity(Intent.createChooser(sendIntent, "Export Audiobook Bookmarks (.md)"))
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val data = intent?.data?.toString() ?: return
        if (data.contains("#pair=") || data.contains("pin=") || data.startsWith("gdrivestream://")) {
            vm.handleQrOrLink(data)
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
            }
        }
    }
}
