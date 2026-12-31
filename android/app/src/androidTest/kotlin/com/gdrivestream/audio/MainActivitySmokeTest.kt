package com.gdrivestream.audio

import android.Manifest
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gdrivestream.audio.ui.MainActivity
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Emulator smoke tests. These run on the API-level matrix in
 * .github/workflows/ci.yml and are the stand-in for "does it install and
 * render on a device I don't own".
 */
@RunWith(AndroidJUnit4::class)
class MainActivitySmokeTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun setUp() {
        // Avoid the POST_NOTIFICATIONS system dialog covering the UI on API 33+.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            runCatching {
                instrumentation.uiAutomation.grantRuntimePermission(
                    instrumentation.targetContext.packageName,
                    Manifest.permission.POST_NOTIFICATIONS,
                )
            }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun tearDown() {
        scenario.close()
    }

    @Test
    fun welcomeScreenRendersWithoutCrash() {
        compose.onNodeWithText("Listen Anywhere").assertIsDisplayed()
        compose.onNodeWithContentDescription("Menu").assertIsDisplayed()
        compose.onNodeWithText("Dropbox").assertIsDisplayed()
        compose.onNodeWithText("OneDrive").assertIsDisplayed()
        compose.onNodeWithText("WebDAV").assertIsDisplayed()
        compose.onNodeWithText("Scan Kindle QR Code").assertIsDisplayed()
    }

    @Test
    fun drawerOpensSettingsAndBackReturns() {
        compose.onNodeWithContentDescription("Menu").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Scan Kindle QR").assertIsDisplayed()

        compose.onNodeWithText("Settings").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Back").assertIsDisplayed()

        compose.onNodeWithText("AMOLED").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Light").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Dark").performScrollTo().performClick()
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Menu").assertIsDisplayed()
    }

    @Test
    fun settingsSelfDiagnosticsRendersReadinessReport() {
        compose.onNodeWithContentDescription("Menu").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Settings").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Run Self-Check").performScrollTo().performClick()
        compose.waitForIdle()

        compose.onNodeWithText("checks ready", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Copy Report").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Cloud Account Credentials").performScrollTo().assertIsDisplayed()
    }
}
