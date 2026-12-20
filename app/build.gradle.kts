plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "app.rebanho"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.rebanho"
        minSdk = 28 // Galaxy Note 8 tops out at Android 9
        targetSdk = 35
        versionCode = 10
        versionName = "0.6.0"
        // Only the languages the app is translated to; drops partial ones from libraries.
        resourceConfigurations += listOf("en", "pt", "es", "fr", "de")
    }

    // The author's release key, from the environment of the machine that publishes GitHub
    // releases. Without it (F-Droid, anyone building from source) the APK comes out unsigned;
    // F-Droid checks that its build matches the published one and ships it with this signature.
    val releaseKeystore = System.getenv("REBANHO_KEYSTORE")
    signingConfigs {
        if (releaseKeystore != null) create("release") {
            storeFile = file(releaseKeystore)
            storePassword = System.getenv("REBANHO_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("REBANHO_KEY_ALIAS") ?: "rebanho"
            keyPassword = System.getenv("REBANHO_KEY_PASSWORD") ?: System.getenv("REBANHO_KEYSTORE_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (releaseKeystore != null) signingConfig = signingConfigs.getByName("release")
            vcsInfo.include = false
        }
    }
    dependenciesInfo {
        // Google-signed dependency metadata; F-Droid asks apps to leave it out.
        includeInApk = false
        includeInBundle = false
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    packaging {
        resources {
            excludes += setOf("META-INF/versions/*/OSGI-INF/MANIFEST.MF", "META-INF/versions/**", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*")
        }
    }
}

dependencies {
    implementation(project(":protocol"))
    implementation(project(":terminal"))

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-process:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation(kotlin("test"))
}

// Baseline profiles come out different on every build, which breaks reproducible builds
// (F-Droid compares its build with the published APK byte for byte). Leave them out.
tasks.whenTaskAdded {
    if (name.contains("ArtProfile")) enabled = false
}
