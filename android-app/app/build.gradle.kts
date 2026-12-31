import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

// Single source of truth for monotonic versionCode and semantic versionName.
val versionPropsFile = rootProject.file("version.properties")
val versionProps = Properties().apply {
    if (versionPropsFile.exists()) {
        versionPropsFile.inputStream().use { load(it) }
    }
}
val appVersionCode = (System.getenv("ANDROID_VERSION_CODE")
    ?: versionProps.getProperty("VERSION_CODE")
    ?: "1").toInt()
val appVersionName = (System.getenv("ANDROID_VERSION_NAME")
    ?: versionProps.getProperty("VERSION_NAME")
    ?: "1.0.0").trim()

val githubRepoSlug = (System.getenv("GIGAPOWER_GITHUB_REPO") ?: "")
    .trim()
    .ifEmpty { "sameernasir36859-wq/GIGAPOWERBMS" }
val dashboardManifestUrl = (System.getenv("GIGAPOWER_DASHBOARD_MANIFEST_URL")
    ?: "https://gen-lang-client-0588372091.web.app/dashboard-manifest.json").trim()

// Release signing credentials are read strictly from environment / GitHub Secrets.
// Never commit keystores or auto-generate an incompatible signing certificate.
val keystorePath = System.getenv("ANDROID_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
val keystorePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
val keyAliasValue = System.getenv("ANDROID_KEY_ALIAS")?.takeIf { it.isNotBlank() }
val keyPasswordValue = System.getenv("ANDROID_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
val hasReleaseSigning = keystorePath != null &&
    file(keystorePath).exists() &&
    keystorePassword != null &&
    keyAliasValue != null &&
    keyPasswordValue != null

// Automatically activate Google Services plugin as soon as a genuine app/google-services.json is placed.
val googleServicesFile = file("google-services.json")
if (googleServicesFile.exists()) {
    val rawGoogleServices = googleServicesFile.readText()
    if (rawGoogleServices.contains("REPLACE_WITH_") || rawGoogleServices.contains("YOUR_")) {
        throw GradleException(
            "Invalid android-app/app/google-services.json: template placeholders detected. " +
                "Download the genuine google-services.json for com.solarwatch.bmspro from Firebase Console."
        )
    }
    apply(plugin = "com.google.gms.google-services")
}

android {
    namespace = "com.solarwatch.bmspro"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.solarwatch.bmspro"
        minSdk = 29 // Android 10+
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName

        buildConfigField("String", "GITHUB_REPO", "\"${githubRepoSlug.replace("\"", "")}\"")
        buildConfigField("String", "DASHBOARD_MANIFEST_URL", "\"${dashboardManifestUrl.replace("\"", "")}\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePassword
                keyAlias = keyAliasValue
                keyPassword = keyPasswordValue
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.8.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")

    // Firebase BoM: Auth, Cloud Firestore (named DB), Realtime Database, and Cloud Messaging
    implementation(platform("com.google.firebase:firebase-bom:33.4.0"))
    implementation("com.google.firebase:firebase-auth-ktx")
    implementation("com.google.firebase:firebase-firestore-ktx")
    implementation("com.google.firebase:firebase-database-ktx")
    implementation("com.google.firebase:firebase-messaging-ktx")

    // Credential Manager + Google ID for genuine Google Sign-In into Firebase Auth
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")

    // Room persistent offline BLE telemetry cache (deduplicated by ownerUid + deviceId + sequenceNumber)
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // WorkManager for battery-aware periodic GitHub Release update checks
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    testImplementation("junit:junit:4.13.2")
}
