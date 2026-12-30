plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// One key for every build, committed on purpose so the in-app updater can
// replace the installed APK. Release builds fail when this file is missing
// instead of silently falling back to a debug signature.
val releaseStore = rootProject.file("keystore/openharness-release.jks")

// Optional build-time defaults for the Google OAuth desktop client. They can
// also be left empty and entered once inside Settings > Integrations; nothing
// secret is hard-coded in the repository.
fun kotlinString(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
val googleOAuthClientId: String =
    (providers.gradleProperty("googleOAuthClientId").orNull ?: System.getenv("GOOGLE_OAUTH_CLIENT_ID") ?: "").trim()
val googleOAuthClientSecret: String =
    (providers.gradleProperty("googleOAuthClientSecret").orNull ?: System.getenv("GOOGLE_OAUTH_CLIENT_SECRET") ?: "").trim()

android {
    namespace = "io.openharness.mobile"
    compileSdk = 34

    defaultConfig {
        applicationId = "io.openharness.mobile"
        minSdk = 24 // Android 7.0 (Nougat); 7.1 is API 25 and is covered too.
        targetSdk = 34
        versionCode = 77
        versionName = "0.9.61"
        buildConfigField("String", "GOOGLE_OAUTH_CLIENT_ID", kotlinString(googleOAuthClientId))
        buildConfigField("String", "GOOGLE_OAUTH_CLIENT_SECRET", kotlinString(googleOAuthClientSecret))
    }

    signingConfigs {
        if (releaseStore.exists()) {
            create("release") {
                storeFile = releaseStore
                storePassword = "openharness"
                keyAlias = "openharness"
                keyPassword = "openharness"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    compileOptions {
        // java.time and other JDK 8+ APIs are missing before API 26, so the
        // desugared backport is bundled into the APK.
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        // VERSION_NAME / VERSION_CODE, shown by the in-app updater.
        buildConfig = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        resources.excludes += "/META-INF/mailcap"
        resources.excludes += "/META-INF/mimetypes.default"
        resources.excludes += "/META-INF/NOTICE.md"
        resources.excludes += "/META-INF/LICENSE.md"
    }
}

tasks.configureEach {
    if (name == "assembleRelease" || name == "bundleRelease") {
        doFirst {
            if (!releaseStore.exists()) {
                throw GradleException("Keystore de release manquant : $releaseStore")
            }
        }
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.2")

    val composeBom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.6")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Gmail integration: IMAP/SMTP without a Google OAuth client.
    implementation("com.sun.mail:android-mail:1.6.7")
    implementation("com.sun.mail:android-activation:1.6.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    // Real org.json in JVM tests (android.jar only ships stubs).
    testImplementation("org.json:json:20240303")
}
