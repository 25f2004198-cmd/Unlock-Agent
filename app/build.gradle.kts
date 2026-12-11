// Build number = the GitHub Actions run number (1 for local builds). It must keep growing so
// each APK installs as an update; renaming the workflow file would restart the count.
val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.unlockagent"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.unlockagent"
        minSdk = 26
        targetSdk = 35
        versionCode = buildNumber
        versionName = "0.1.$buildNumber"
    }

    signingConfigs {
        // Fixed debug key committed to the repo so every CI build has the same
        // signature and can be installed over the previous one.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    // Two versions with the same identity (install either over the other, data kept):
    // "standard" has no accessibility service, so Play Protect only warns when installing;
    // "strong" adds the accessibility lock (src/strong/AndroidManifest.xml), which Play Protect's
    // enhanced fraud protection can block for downloaded apps.
    flavorDimensions += "lock"
    productFlavors {
        create("standard") {
            dimension = "lock"
            resValue("bool", "strong_lock", "false")
        }
        create("strong") {
            dimension = "lock"
            resValue("bool", "strong_lock", "true")
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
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
}
