import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Set by build-apk.sh: the version goes up with every change to the app, so the
// installed app can tell when the server has a newer one
val shiruVersion = (findProperty("shiru.versionCode") as String?)?.toInt() ?: 1
// The Shiru server as phones reach it (the web app's address: the API is under it),
// built into the app: SHIRU_SERVER=https://… or -Pshiru.server=https://…
val shiruServer = ((findProperty("shiru.server") as String?) ?: System.getenv("SHIRU_SERVER"))
    ?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
val buildsAnApp = gradle.startParameter.taskNames.any {
    listOf("assemble", "install", "bundle", "package").any { word -> it.contains(word, ignoreCase = true) }
}
if (buildsAnApp && shiruServer == null) {
    throw GradleException("Set the server's address for the app: SHIRU_SERVER=https://your-server (see .env.example)")
}

// The release key lives outside the repo; without it, release builds are signed with the
// debug key (fine for trying out, but an update must be signed with the same key)
val signing = File(System.getProperty("user.home"), ".config/shiru-android/signing.properties")
    .takeIf { it.isFile }
    ?.let { file -> Properties().apply { file.inputStream().use(::load) } }

android {
    namespace = "app.shiru"
    // Compose 1.13 compiles against Android 17's first minor release
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "app.shiru"
        minSdk = 29
        targetSdk = 37
        versionCode = shiruVersion
        versionName = "1.$shiruVersion"
        buildConfigField("String", "SERVER", "\"${shiruServer ?: ""}\"")
        // Plain http is allowed only when the server itself is on http (a home network)
        manifestPlaceholders["networkSecurity"] =
            if (shiruServer?.startsWith("http://") == true) "network_security_http" else "network_security"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (signing != null) {
            create("release") {
                storeFile = file(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // R8: unused code removed and the rest optimised; smaller and faster to start
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/*.version", "DebugProbesKt.bin")
    }

    dependenciesInfo {
        // Only for the Play Store, which this isn't on
        includeInApk = false
        includeInBundle = false
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.core.ktx)
    implementation(libs.browser)
    implementation(libs.profileinstaller)
    implementation(libs.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.coil.okhttp)
    implementation(libs.jsoup)
    implementation(libs.serialization.json)
    implementation(libs.coroutines.android)

    testImplementation(libs.junit)
}
