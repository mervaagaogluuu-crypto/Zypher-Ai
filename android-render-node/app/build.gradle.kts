import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val zypherRelease = Properties().also { properties ->
    rootProject.file("release.properties").inputStream().use { input -> properties.load(input) }
}
val zypherAppVersion = zypherRelease.getProperty("APP_VERSION")
val zypherVersionCode = zypherRelease.getProperty("VERSION_CODE").toInt()
val zypherCoreVersion = zypherRelease.getProperty("CORE_VERSION")

android {
    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("zypher-debug.keystore")
            // Never keep signing credentials in the repository. CI supplies these
            // values through protected GitHub Actions secrets.
            storePassword = providers.gradleProperty("ZYPHER_DEBUG_STORE_PASSWORD")
                .orElse(providers.environmentVariable("ZYPHER_DEBUG_STORE_PASSWORD"))
                .orNull ?: throw GradleException("Missing ZYPHER_DEBUG_STORE_PASSWORD; refusing to build with embedded signing credentials.")
            keyAlias = "zypher-debug"
            keyPassword = providers.gradleProperty("ZYPHER_DEBUG_KEY_PASSWORD")
                .orElse(providers.environmentVariable("ZYPHER_DEBUG_KEY_PASSWORD"))
                .orNull ?: throw GradleException("Missing ZYPHER_DEBUG_KEY_PASSWORD; refusing to build with embedded signing credentials.")
        }
    }

    // The sideloadable release APK uses the same persistent update key as debug
    // so it can upgrade the already-installed Zypher app without a signature mismatch.
    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    namespace = "studio.zypher.rendernode"
    compileSdk = 35

    defaultConfig {
        applicationId = "studio.zypher.rendernode"
        minSdk = 29
        targetSdk = 35
        versionCode = zypherVersionCode
        versionName = zypherAppVersion
        buildConfigField("String", "CORE_VERSION", "\"$zypherCoreVersion\"")
        ndk { abiFilters += listOf("arm64-v8a") }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_shared")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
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

dependencies {
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    // Android SDK stubs org.json methods in local unit tests; use the real API-compatible parser.
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")

    // CI builds this exact ExecuTorch 1.5.1 AAR with Vulkan + ETDump enabled.
    implementation(files("libs/executorch.aar"))
    implementation("com.facebook.fbjni:fbjni:0.7.0")
    implementation("com.facebook.soloader:nativeloader:0.10.5")
    implementation("androidx.core:core:1.15.0")
    implementation("androidx.core:core-ktx:1.15.0")
    // Media3 ExoPlayer provides reliable MP4 video-surface rendering on modern Android devices.
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
}
