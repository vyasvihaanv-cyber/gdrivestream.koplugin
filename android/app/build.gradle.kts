plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.gdrivestream.audio"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.gdrivestream.audio"
        minSdk = 26
        targetSdk = 35
        versionCode = 11
        versionName = "1.15.0-beta.3"

        val webCid = (project.findProperty("GDS_WEB_CLIENT_ID") as String?) ?: System.getenv("GDS_WEB_CLIENT_ID") ?: ""
        val webSec = (project.findProperty("GDS_WEB_CLIENT_SECRET") as String?) ?: System.getenv("GDS_WEB_CLIENT_SECRET") ?: ""
        val proxyUrl = (project.findProperty("GDS_TOKEN_PROXY_URL") as String?) ?: System.getenv("GDS_TOKEN_PROXY_URL") ?: ""
        val dbxAppKey = (project.findProperty("GDS_DROPBOX_APP_KEY") as String?) ?: System.getenv("GDS_DROPBOX_APP_KEY") ?: ""
        val oneDriveCid = (project.findProperty("GDS_ONEDRIVE_CLIENT_ID") as String?) ?: System.getenv("GDS_ONEDRIVE_CLIENT_ID") ?: ""
        buildConfigField("String", "GDS_DEFAULT_WEB_CLIENT_ID", "\"${webCid.replace("\"", "\\\"")}\"")
        buildConfigField("String", "GDS_DEFAULT_WEB_CLIENT_SECRET", "\"${webSec.replace("\"", "\\\"")}\"")
        buildConfigField("String", "GDS_DEFAULT_TOKEN_PROXY_URL", "\"${proxyUrl.replace("\"", "\\\"")}\"")
        buildConfigField("String", "GDS_DEFAULT_DROPBOX_APP_KEY", "\"${dbxAppKey.replace("\"", "\\\"")}\"")
        buildConfigField("String", "GDS_DEFAULT_ONEDRIVE_CLIENT_ID", "\"${oneDriveCid.replace("\"", "\\\"")}\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("releaseOptional") {
            val ksPath = (project.findProperty("GDS_KEYSTORE_PATH") as String?) ?: System.getenv("GDS_KEYSTORE_PATH")
            if (!ksPath.isNullOrBlank() && file(ksPath).exists()) {
                storeFile = file(ksPath)
                storePassword = (project.findProperty("GDS_KEYSTORE_PASS") as String?) ?: System.getenv("GDS_KEYSTORE_PASS") ?: ""
                keyAlias = (project.findProperty("GDS_KEY_ALIAS") as String?) ?: System.getenv("GDS_KEY_ALIAS") ?: ""
                keyPassword = (project.findProperty("GDS_KEY_PASS") as String?) ?: System.getenv("GDS_KEY_PASS") ?: ""
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val relOpt = signingConfigs.getByName("releaseOptional")
            signingConfig = if (relOpt.storeFile != null) relOpt else signingConfigs.getByName("debug")
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.browser:browser:1.8.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-guava:1.9.0")

    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.media3:media3-exoplayer:1.5.0")
    implementation("androidx.media3:media3-session:1.5.0")
    implementation("androidx.media3:media3-datasource-okhttp:1.5.0")

    implementation("com.google.android.gms:play-services-auth:21.2.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")

    androidTestImplementation("androidx.test:core-ktx:1.6.1")
    androidTestImplementation("androidx.test.ext:junit-ktx:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.10.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
