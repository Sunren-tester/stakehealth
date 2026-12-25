import java.io.File
import java.util.Properties

// Stake Health: standalone app, independent of :app (ArbRadar).
// No google-services / Firebase: all data comes from public RPC on the phone.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}


// Release signing: read from a properties file OUTSIDE the repo, path in env STAKEHEALTH_KEYSTORE_PROPERTIES.
// Without it, the release build is unsigned (debug builds are unaffected).
val keystoreProps = System.getenv("STAKEHEALTH_KEYSTORE_PROPERTIES")?.let { path ->
    Properties().apply { File(path).inputStream().use { load(it) } }
}

android {
    namespace = "app.stakehealth.seeker"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.stakehealth.seeker"
        minSdk = 26
        targetSdk = 35
        versionCode = 5
        versionName = "1.2.0"
    }

    signingConfigs {
        if (keystoreProps != null) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (keystoreProps != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true // screens are drawn in tests (ScreensTest)
        unitTests.all {
            // The live smoke test (LiveSmokeTest) runs only with STAKEHEALTH_LIVE=1; make the env an
            // input so toggling it re-runs the task instead of reporting it up to date.
            listOf("LIVE", "RUNS", "SKIP_HISTORY").forEach { k -> it.inputs.property("stakehealth$k", System.getenv("STAKEHEALTH_$k") ?: "") }
            it.testLogging { showStandardStreams = true }
        }
    }

    packaging {
        // bcprov is a multi-release jar; its per-version OSGi manifests collide in the APK.
        resources.excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    // Day 3: ViewModel holding the screen state (survives rotation).
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.4")

    // Day 2: SolanaRpc / CoinGecko clients (plain OkHttp + org.json).
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // Day 5: hourly background check of watched addresses (local notifications, no server).
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    // Mobile Wallet Adapter: authorize, plus two explicit user-initiated signing flows (verify message, deactivate stake).
    implementation("com.solanamobile:mobile-wallet-adapter-clientlib-ktx:2.0.7") {
        // The library ships its test dependencies, which add exported test activities to the app.
        exclude(group = "androidx.test")
        exclude(group = "androidx.test.ext")
        exclude(group = "androidx.test.espresso")
        exclude(group = "junit")
    }
    // Hackathon: on-device Ed25519 check of the "verify wallet" signature (Ed25519Signer only).
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    // Real org.json for JVM unit tests (android.jar only ships stubs).
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.7.3")
    // Draws the screens without a phone or emulator.
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation(platform("androidx.compose:compose-bom:2024.09.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
