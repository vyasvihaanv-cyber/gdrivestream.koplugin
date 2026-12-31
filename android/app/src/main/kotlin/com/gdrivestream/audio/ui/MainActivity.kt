package com.gdrivestream.audio.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.gdrivestream.audio.BuildConfig
import com.gdrivestream.audio.GdsApp
import com.gdrivestream.audio.data.NaturalSort
import com.gdrivestream.audio.model.ThemeMode
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private val vm: PlayerControllerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()
        handleIncomingIntent(intent)

        setContent {
            val ui by vm.uiState.collectAsState()
            val themeMode = ThemeMode.fromId(ui.prefs.themeMode)
            GdsTheme(themeMode = themeMode) {
                val isLightSystemBar = GdsColors.isLight
                LaunchedEffect(isLightSystemBar) {
                    enableEdgeToEdge(
                        statusBarStyle = if (isLightSystemBar) {
                            SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                        } else {
                            SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                        },
                        navigationBarStyle = if (isLightSystemBar) {
                            SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                        } else {
                            SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                        },
                    )
                }
                val drawerState = rememberDrawerState(DrawerValue.Closed)
                val snackbarHostState = remember { SnackbarHostState() }
                val scope = rememberCoroutineScope()
                var showSignOutDialog by remember { mutableStateOf(false) }
                var showStatsDialog by remember { mutableStateOf(false) }
                var showStatusDialog by remember { mutableStateOf(false) }
                var miniDismissed by remember { mutableStateOf(false) }
                LaunchedEffect(ui.activeKey, ui.currentTrackIndex, ui.isPlaying) {
                    if (ui.isPlaying) miniDismissed = false
                }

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

                fun openQrScanner() {
                    val opts = ScanOptions().apply {
                        setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                        setPrompt("Scan Kindle Setup or Companion QR Code")
                        setBeepEnabled(false)
                        setOrientationLocked(false)
                    }
                    qrLauncher.launch(opts)
                }

                fun exportBookmarks() {
                    val md = vm.buildBookmarksMarkdownForShare() ?: return
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/markdown"
                        putExtra(Intent.EXTRA_SUBJECT, "GDriveStream-Bookmarks.md")
                        putExtra(Intent.EXTRA_TEXT, md)
                    }
                    startActivity(Intent.createChooser(sendIntent, "Export Audiobook Bookmarks (.md)"))
                }

                val openLocalPicker: () -> Unit = {
                    localAudioPicker.launch(arrayOf("audio/*", "*/*"))
                }

                LaunchedEffect(ui.pendingGoogleSignInTrigger) {
                    if (ui.pendingGoogleSignInTrigger > 0 && ui.webClientIdInput.isNotBlank()) {
                        launchNativeGoogleAccountPicker(ui.webClientIdInput.trim())
                    }
                }

                val isConnected = ui.creds?.hasValidAuth() == true || ui.lan != null
                val hasActiveWorkspace = isConnected || ui.playlist.isNotEmpty()

                BackHandler(enabled = drawerState.isOpen || ui.isPlayerOpen || ui.isSettingsOpen) {
                    when {
                        drawerState.isOpen -> scope.launch { drawerState.close() }
                        ui.isPlayerOpen -> vm.closePlayer()
                        ui.isSettingsOpen -> vm.closeSettings()
                    }
                }

                // Transient status messages render as M3 Snackbars instead of
                // taking up vertical space inline above the content.
                LaunchedEffect(ui.banner) {
                    val banner = ui.banner
                    if (banner == null) {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        return@LaunchedEffect
                    }
                    snackbarHostState.showSnackbar(
                        GdsSnackbarVisuals(
                            message = banner.text,
                            isError = banner.isError,
                            withDismissAction = true,
                            duration = if (banner.isError) SnackbarDuration.Long else SnackbarDuration.Short,
                        )
                    )
                    vm.dismissBanner()
                }

                ModalNavigationDrawer(
                    drawerState = drawerState,
                    gesturesEnabled = !ui.isSettingsOpen,
                    drawerContent = {
                        ModalDrawerSheet(
                            drawerContainerColor = GdsColors.SurfaceElevated,
                            drawerContentColor = GdsColors.TextPrimary,
                            modifier = Modifier.widthIn(max = 310.dp).fillMaxHeight(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .navigationBarsPadding(),
                            ) {
                                // Drawer Identity Header (clears status bar)
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(
                                            Brush.verticalGradient(
                                                listOf(GdsColors.HeroGradientTop, GdsColors.SurfaceElevated)
                                            )
                                        )
                                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                                        .padding(horizontal = 20.dp, vertical = 18.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(42.dp)
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(GdsColors.AccentSoft),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Headphones,
                                                contentDescription = null,
                                                tint = GdsColors.Accent,
                                                modifier = Modifier.size(22.dp),
                                            )
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "GDriveStream Audio",
                                                fontWeight = FontWeight.ExtraBold,
                                                fontSize = 16.sp,
                                                color = GdsColors.TextPrimary,
                                            )
                                            Text(
                                                text = "v${BuildConfig.VERSION_NAME}",
                                                fontSize = 11.sp,
                                                color = GdsColors.TextMuted,
                                            )
                                        }
                                    }

                                    Spacer(Modifier.height(12.dp))
                                    val driveStatus = when {
                                        ui.creds?.authMode == "api_key" -> "Google Drive · Shared Folder"
                                        ui.creds?.hasValidAuth() == true -> "${ui.creds?.providerDisplayName()} · ${ui.creds?.rootFolderName ?: "Root"}"
                                        else -> "Cloud · Not signed in"
                                    }
                                    val kindleStatus = when {
                                        ui.lan != null -> "Kindle · Wi-Fi Paired"
                                        ui.lastKindlePushedHost != null -> "Kindle · Credentials Sent"
                                        else -> "Kindle · Cloud Sync Ready"
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        StatusBadge(
                                            text = driveStatus,
                                            textColor = if (ui.creds?.hasValidAuth() == true) GdsColors.GreenText else GdsColors.WarnText,
                                            bgColor = if (ui.creds?.hasValidAuth() == true) GdsColors.GreenBg else GdsColors.WarnBg,
                                            borderColor = if (ui.creds?.hasValidAuth() == true) GdsColors.GreenBorder else GdsColors.WarnBorder,
                                        )
                                    }
                                    Spacer(Modifier.height(5.dp))
                                    Text(
                                        text = kindleStatus,
                                        fontSize = 11.sp,
                                        color = GdsColors.TextMuted,
                                    )
                                }

                                HorizontalDivider(color = GdsColors.Border)

                                val drawerScroll = rememberScrollState()
                                val drawerItemColors = NavigationDrawerItemDefaults.colors(
                                    selectedContainerColor = GdsColors.AccentSoft,
                                    unselectedContainerColor = Color.Transparent,
                                    selectedIconColor = GdsColors.Accent,
                                    unselectedIconColor = GdsColors.TextMuted,
                                    selectedTextColor = GdsColors.TextPrimary,
                                    unselectedTextColor = GdsColors.TextPrimary,
                                )

                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .verticalScroll(drawerScroll)
                                        .padding(vertical = 8.dp),
                                ) {
                                    if (ui.savedAccounts.isNotEmpty()) {
                                        Text(
                                            text = "CLOUD SOURCES",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = GdsColors.TextMuted,
                                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                                        )
                                        ui.savedAccounts.forEach { acc ->
                                            val isSelected = ui.creds?.effectiveAccountId() == acc.effectiveAccountId()
                                            NavigationDrawerItem(
                                                label = {
                                                    Column {
                                                        Text(
                                                            text = acc.accountDisplayTitle(),
                                                            fontWeight = FontWeight.SemiBold,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                        Text(
                                                            text = acc.providerDisplayName(),
                                                            fontSize = 11.sp,
                                                            color = GdsColors.TextMuted,
                                                        )
                                                    }
                                                },
                                                icon = {
                                                    Icon(
                                                        imageVector = if (isSelected) Icons.Default.Check else Icons.Default.Cloud,
                                                        contentDescription = null,
                                                    )
                                                },
                                                selected = isSelected,
                                                onClick = {
                                                    scope.launch { drawerState.close() }
                                                    if (!isSelected) {
                                                        vm.switchCloudAccount(acc.effectiveAccountId())
                                                    }
                                                },
                                                colors = drawerItemColors,
                                                modifier = Modifier.padding(horizontal = 12.dp),
                                            )
                                        }
                                        NavigationDrawerItem(
                                            label = { Text("Add Cloud Account…", fontWeight = FontWeight.SemiBold) },
                                            icon = { Icon(Icons.Default.Add, contentDescription = null) },
                                            selected = false,
                                            onClick = {
                                                scope.launch { drawerState.close() }
                                                vm.openSettings()
                                            },
                                            colors = drawerItemColors,
                                            modifier = Modifier.padding(horizontal = 12.dp),
                                        )
                                        HorizontalDivider(
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                            color = GdsColors.Border,
                                        )
                                    }

                                    NavigationDrawerItem(
                                        label = { Text("Scan Kindle QR", fontWeight = FontWeight.SemiBold) },
                                        icon = { Icon(Icons.Default.QrCodeScanner, contentDescription = null) },
                                        selected = false,
                                        onClick = {
                                            scope.launch { drawerState.close() }
                                            openQrScanner()
                                        },
                                        colors = drawerItemColors,
                                        modifier = Modifier.padding(horizontal = 12.dp),
                                    )

                                    NavigationDrawerItem(
                                        label = { Text("Sync Progress Now", fontWeight = FontWeight.SemiBold) },
                                        icon = { Icon(Icons.Default.Sync, contentDescription = null) },
                                        selected = false,
                                        onClick = {
                                            scope.launch { drawerState.close() }
                                            if (isConnected) {
                                                vm.syncAll(interactive = true)
                                            } else {
                                                vm.showBanner("Sign in or scan a Kindle QR first.", isError = true)
                                            }
                                        },
                                        colors = drawerItemColors,
                                        modifier = Modifier.padding(horizontal = 12.dp),
                                    )

                                    NavigationDrawerItem(
                                        label = { Text("Play Local Audio File", fontWeight = FontWeight.SemiBold) },
                                        icon = { Icon(Icons.Default.AudioFile, contentDescription = null) },
                                        selected = false,
                                        onClick = {
                                            scope.launch { drawerState.close() }
                                            openLocalPicker()
                                        },
                                        colors = drawerItemColors,
                                        modifier = Modifier.padding(horizontal = 12.dp),
                                    )

                                    NavigationDrawerItem(
                                        label = { Text("Listening Stats & Streaks", fontWeight = FontWeight.SemiBold) },
                                        icon = { Icon(Icons.Default.LocalFireDepartment, contentDescription = null) },
                                        selected = false,
                                        onClick = {
                                            scope.launch { drawerState.close() }
                                            showStatsDialog = true
                                        },
                                        colors = drawerItemColors,
                                        modifier = Modifier.padding(horizontal = 12.dp),
                                    )

                                    NavigationDrawerItem(
                                        label = { Text("Export Bookmarks (.md)", fontWeight = FontWeight.SemiBold) },
                                        icon = { Icon(Icons.Default.BookmarkBorder, contentDescription = null) },
                                        selected = false,
                                        onClick = {
                                            scope.launch { drawerState.close() }
                                            exportBookmarks()
                                        },
                                        colors = drawerItemColors,
                                        modifier = Modifier.padding(horizontal = 12.dp),
                                    )

                                    HorizontalDivider(
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                        color = GdsColors.Border,
                                    )

                                    NavigationDrawerItem(
                                        label = { Text("Settings", fontWeight = FontWeight.SemiBold) },
                                        icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                                        selected = ui.isSettingsOpen,
                                        onClick = {
                                            scope.launch { drawerState.close() }
                                            vm.openSettings()
                                        },
                                        colors = drawerItemColors,
                                        modifier = Modifier.padding(horizontal = 12.dp),
                                    )
                                }

                                if (isConnected) {
                                    HorizontalDivider(color = GdsColors.Border)
                                    Column(modifier = Modifier.padding(16.dp)) {
                                        OutlinedButton(
                                            onClick = {
                                                scope.launch { drawerState.close() }
                                                showSignOutDialog = true
                                            },
                                            modifier = Modifier.fillMaxWidth().height(48.dp),
                                            shape = RoundedCornerShape(12.dp),
                                            border = BorderStroke(1.dp, GdsColors.DangerBorder),
                                            colors = ButtonDefaults.outlinedButtonColors(
                                                containerColor = GdsColors.DangerBg,
                                                contentColor = GdsColors.DangerText,
                                            ),
                                        ) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.Logout,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text("Sign Out", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                        }
                                    }
                                }
                            }
                        }
                    },
                ) {
                    Scaffold(
                        containerColor = GdsColors.Bg,
                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                        snackbarHost = { GdsSnackbarHost(snackbarHostState) },
                        topBar = {
                            Surface(color = GdsColors.SurfaceElevated) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .windowInsetsPadding(
                                            WindowInsets.safeDrawing.only(
                                                WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                                            )
                                        ),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(54.dp)
                                            .padding(horizontal = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (ui.isSettingsOpen) {
                                            IconButton(onClick = { vm.closeSettings() }) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                                    contentDescription = "Back",
                                                    tint = GdsColors.TextPrimary,
                                                )
                                            }
                                        } else {
                                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                                Icon(
                                                    imageVector = Icons.Default.Menu,
                                                    contentDescription = "Menu",
                                                    tint = GdsColors.TextPrimary,
                                                )
                                            }
                                        }

                                        val provShort = ui.creds?.providerDisplayName()?.let { if (it == "Google Drive") "Drive" else it } ?: "Cloud"
                                        val headerTitle = when {
                                            ui.isSettingsOpen -> "Settings"
                                            !hasActiveWorkspace -> "GDriveStream"
                                            ui.activeTab == MainTab.CONTINUE -> "Home"
                                            ui.activeTab == MainTab.LIBRARY -> "$provShort Library"
                                            ui.activeTab == MainTab.BOOKS -> "Books & Notes"
                                            else -> "GDriveStream"
                                        }
                                        Text(
                                            text = headerTitle,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 18.sp,
                                            color = GdsColors.TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )

                                        CompactConnectionDot(
                                            lan = ui.lan,
                                            creds = ui.creds,
                                            onClick = { showStatusDialog = true },
                                        )

                                        if (isConnected) {
                                            val inf = rememberInfiniteTransition(label = "syncSpin")
                                            val angle by inf.animateFloat(
                                                initialValue = 0f,
                                                targetValue = 360f,
                                                animationSpec = infiniteRepeatable(
                                                    animation = tween(durationMillis = 900, easing = LinearEasing)
                                                ),
                                                label = "syncAngle",
                                            )
                                            IconButton(
                                                onClick = { vm.syncAll(interactive = true) },
                                                enabled = !ui.isSyncing,
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Sync,
                                                    contentDescription = "Sync Now",
                                                    tint = if (ui.isSyncing) GdsColors.Accent else GdsColors.TextPrimary,
                                                    modifier = if (ui.isSyncing) Modifier.rotate(angle) else Modifier,
                                                )
                                            }
                                        } else {
                                            Spacer(Modifier.width(8.dp))
                                        }
                                    }
                                    HorizontalDivider(color = GdsColors.Border)
                                }
                            }
                        },
                        bottomBar = {
                            if (hasActiveWorkspace && !ui.isSettingsOpen) {
                                Surface(color = GdsColors.SurfaceElevated) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .navigationBarsPadding(),
                                    ) {
                                        HorizontalDivider(color = GdsColors.Border)
                                        NavigationBar(
                                            containerColor = GdsColors.SurfaceElevated,
                                            windowInsets = WindowInsets(0, 0, 0, 0),
                                        ) {
                                            val itemColors = NavigationBarItemDefaults.colors(
                                                selectedIconColor = GdsColors.Accent,
                                                selectedTextColor = GdsColors.Accent,
                                                unselectedIconColor = GdsColors.TextMuted,
                                                unselectedTextColor = GdsColors.TextMuted,
                                                indicatorColor = GdsColors.AccentSoft,
                                            )
                                            NavigationBarItem(
                                                selected = ui.activeTab == MainTab.CONTINUE,
                                                onClick = { vm.selectTab(MainTab.CONTINUE) },
                                                icon = { Icon(Icons.Default.Home, contentDescription = null) },
                                                label = { Text("Home", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                                                colors = itemColors,
                                            )
                                            NavigationBarItem(
                                                selected = ui.activeTab == MainTab.LIBRARY,
                                                onClick = { vm.selectTab(MainTab.LIBRARY) },
                                                icon = { Icon(Icons.Default.FolderOpen, contentDescription = null) },
                                                label = { Text("Library", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                                                colors = itemColors,
                                            )
                                            NavigationBarItem(
                                                selected = ui.activeTab == MainTab.BOOKS,
                                                onClick = { vm.selectTab(MainTab.BOOKS) },
                                                icon = { Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null) },
                                                label = { Text("Books", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                                                colors = itemColors,
                                            )
                                        }
                                    }
                                }
                            }
                        },
                    ) { innerPadding ->
                        val noBottomBar = !hasActiveWorkspace && !ui.isSettingsOpen
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding)
                                .then(if (noBottomBar) Modifier.navigationBarsPadding() else Modifier)
                                .padding(horizontal = 14.dp),
                        ) {
                            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                when {
                                    ui.isSettingsOpen -> SettingsScreen(
                                        ui = ui,
                                        vm = vm,
                                        onNativeGoogleSignIn = {
                                            launchNativeGoogleAccountPicker(ui.webClientIdInput.trim())
                                        },
                                        onScanQr = { openQrScanner() },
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
                                        onExportBookmarks = { exportBookmarks() },
                                    )

                                    !hasActiveWorkspace -> WelcomeConnectScreen(
                                        ui = ui,
                                        vm = vm,
                                        onNativeGoogleSignIn = {
                                            launchNativeGoogleAccountPicker(ui.webClientIdInput.trim())
                                        },
                                        onLaunchOAuthUrl = { url ->
                                            runCatching {
                                                CustomTabsIntent.Builder().build().launchUrl(this@MainActivity, Uri.parse(url))
                                            }.onFailure {
                                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                            }
                                        },
                                        onScanQr = { openQrScanner() },
                                        onPickLocalAudio = openLocalPicker,
                                    )

                                    ui.activeTab == MainTab.CONTINUE -> ContinueScreen(
                                        ui = ui,
                                        vm = vm,
                                        onScanQr = { openQrScanner() },
                                        onPickLocalAudio = openLocalPicker,
                                        onOpenStats = { showStatsDialog = true },
                                    )

                                    ui.activeTab == MainTab.LIBRARY -> LibraryScreen(
                                        ui = ui,
                                        vm = vm,
                                        onPickLocalAudio = openLocalPicker,
                                    )

                                    else -> BooksScreen(ui, vm)
                                }

                                // Floating Pill Mini-Player hovering above Bottom Navigation Bar
                                androidx.compose.animation.AnimatedVisibility(
                                    visible = hasActiveWorkspace && !ui.isSettingsOpen && !ui.isPlayerOpen && ui.playlist.isNotEmpty() && !miniDismissed,
                                    enter = slideInVertically { it / 2 } + fadeIn(),
                                    exit = slideOutVertically { it / 2 } + fadeOut(),
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(bottom = 10.dp),
                                ) {
                                    MiniPlayerBar(
                                        ui = ui,
                                        onOpenPlayer = { vm.openPlayer() },
                                        onTogglePlayPause = { vm.togglePlayPause() },
                                        onRewind = { vm.seekRelativeSeconds(-ui.prefs.skipSeconds) },
                                        onSkipTrack = { delta -> vm.skipTrack(delta) },
                                        onDismiss = {
                                            if (ui.isPlaying) vm.togglePlayPause()
                                            miniDismissed = true
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                // Full-screen Now Playing overlay sheet
                androidx.compose.animation.AnimatedVisibility(
                    visible = ui.isPlayerOpen && hasActiveWorkspace && !ui.isSettingsOpen,
                    enter = slideInVertically { it } + fadeIn(),
                    exit = slideOutVertically { it } + fadeOut(),
                ) {
                    PlayerScreen(
                        ui = ui,
                        vm = vm,
                        onCollapse = { vm.closePlayer() },
                    )
                }

                if (showStatusDialog) {
                    AlertDialog(
                        onDismissRequest = { showStatusDialog = false },
                        containerColor = GdsColors.Card,
                        titleContentColor = GdsColors.TextPrimary,
                        title = { Text("Connection Status") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = ui.creds?.let { "Cloud: ${it.providerDisplayName()}" } ?: "Cloud: Not connected",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = GdsColors.TextPrimary,
                                )
                                Text(
                                    text = ui.lan?.let { "Kindle LAN: ${it.baseUrl}" } ?: "Kindle LAN: Not linked",
                                    fontSize = 13.sp,
                                    color = GdsColors.TextMuted,
                                )
                                Text(
                                    text = ui.syncStatusText,
                                    fontSize = 12.sp,
                                    color = GdsColors.TextMuted,
                                )
                            }
                        },
                        confirmButton = {
                            Button(onClick = {
                                showStatusDialog = false
                                if (isConnected) vm.syncAll(interactive = true) else vm.openSettings()
                            }) {
                                Text(if (isConnected) "Sync Now" else "Settings")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = {
                                showStatusDialog = false
                                vm.openSettings()
                            }) {
                                Text("Settings", color = GdsColors.Accent)
                            }
                        },
                    )
                }

                if (showStatsDialog) {
                    ListeningStatsDialog(
                        stats = ui.listeningStats,
                        onSelectGoalMinutes = { vm.setDailyGoalMinutes(it) },
                        onDismiss = { showStatsDialog = false },
                    )
                }

                if (showSignOutDialog) {
                    AlertDialog(
                        onDismissRequest = { showSignOutDialog = false },
                        containerColor = GdsColors.Card,
                        titleContentColor = GdsColors.TextPrimary,
                        title = { Text("Sign Out?") },
                        text = {
                            Text(
                                text = "This signs out of all connected cloud accounts on this phone and clears the active Kindle link. Your listening history and bookmarks remain saved.",
                                color = GdsColors.TextMuted,
                                fontSize = 13.sp,
                            )
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    showSignOutDialog = false
                                    vm.clearCredentials()
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = GdsColors.Danger,
                                    contentColor = Color.White,
                                ),
                            ) {
                                Text("Sign Out")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showSignOutDialog = false }) {
                                Text("Cancel", color = GdsColors.TextMuted)
                            }
                        },
                    )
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

@Composable
private fun MiniPlayerBar(
    ui: MainUiState,
    onOpenPlayer: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onRewind: () -> Unit,
    onSkipTrack: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val track = ui.playlist.getOrNull(ui.currentTrackIndex) ?: return
    val title = ui.activeTitle.ifBlank { track.name }
    val posSec = ui.positionMs / 1000L
    val durSec = ui.durationMs / 1000L
    val progress = if (durSec > 0L) (posSec.toFloat() / durSec.toFloat()).coerceIn(0f, 1f) else 0f

    val coverKey = ui.activeKey ?: ui.activeFolderId ?: title
    val app = remember { runCatching { GdsApp.instance }.getOrNull() }
    val coverRevs by (app?.coverArt?.revisions ?: remember { kotlinx.coroutines.flow.MutableStateFlow(emptyMap()) }).collectAsState()
    val coverBytes = remember(coverKey, coverRevs[coverKey]) {
        app?.coverArt?.getCachedCoverBytes(coverKey)
    }
    val ambientColor = remember(coverBytes, title) {
        extractAmbientColor(coverBytes, title)
    }

    var dragX by remember(ui.activeKey, ui.currentTrackIndex) { mutableFloatStateOf(0f) }
    var dragY by remember(ui.activeKey, ui.currentTrackIndex) { mutableFloatStateOf(0f) }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = GdsColors.MiniPlayerBg,
        shadowElevation = 10.dp,
        border = BorderStroke(1.dp, ambientColor.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .offset { IntOffset((dragX * 0.45f).roundToInt(), (dragY.coerceAtLeast(0f) * 0.55f).roundToInt()) }
            .pointerInput(ui.activeKey, ui.currentTrackIndex, ui.playlist.size) {
                detectDragGestures(
                    onDragEnd = {
                        if (abs(dragX) > abs(dragY) && abs(dragX) > 90f && ui.playlist.size > 1) {
                            onSkipTrack(if (dragX < 0f) 1 else -1)
                        } else if (dragY > 70f && dragY > abs(dragX)) {
                            onDismiss()
                        }
                        dragX = 0f
                        dragY = 0f
                    },
                    onDragCancel = {
                        dragX = 0f
                        dragY = 0f
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        dragX += dragAmount.x
                        dragY += dragAmount.y
                    },
                )
            }
            .clickable { onOpenPlayer() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            ambientColor.copy(alpha = if (GdsColors.isLight) 0.14f else 0.24f),
                            GdsColors.MiniPlayerBg,
                        ),
                    ),
                ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BookCoverArt(
                    title = title,
                    size = 44.dp,
                    cornerRadius = 11.dp,
                    fontSize = 14.sp,
                    isActive = ui.isPlaying,
                    coverKey = ui.activeKey,
                    coverFolderId = ui.activeFolderId,
                    coverSampleTrack = track,
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = GdsColors.TextPrimary,
                    )
                    val sub = buildString {
                        append(NaturalSort.formatClock(posSec))
                        if (durSec > 0L) append(" / ${NaturalSort.formatClock(durSec)}")
                        if (ui.playlist.size > 1) append(" · Track ${ui.currentTrackIndex + 1}/${ui.playlist.size}")
                    }
                    Text(
                        text = sub,
                        fontSize = 11.sp,
                        color = GdsColors.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = onRewind,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.FastRewind,
                        contentDescription = "Skip back",
                        tint = GdsColors.TextPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = ambientColor,
                    onClick = onTogglePlayPause,
                ) {
                    Box(modifier = Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (ui.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (ui.isPlaying) "Pause" else "Play",
                            tint = Color.White,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp),
                color = ambientColor,
                trackColor = GdsColors.Border.copy(alpha = 0.5f),
            )
        }
    }
}
