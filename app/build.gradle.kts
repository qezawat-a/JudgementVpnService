plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

// CI (/.github/workflows/release.yml) passes -PAPP_VERSION_NAME / -PAPP_VERSION_CODE
// derived from the auto-created git tag; local builds fall back to these defaults.
val appVersionNameProp = project.findProperty("APP_VERSION_NAME")?.toString() ?: "0.1.0"
val appVersionCodeProp = project.findProperty("APP_VERSION_CODE")?.toString()?.toIntOrNull() ?: 100

// Release signing: set KEYSTORE_PATH / KEY_ALIAS / KEY_STORE_PASSWORD / KEY_PASSWORD
// (env or -P props) from CI secrets. Without them the release build stays
// unsigned locally; CI generates an ephemeral keystore when secrets are absent
// (see release.yml) so artifacts always come out signed for testing.
val relKeystorePath = System.getenv("KEYSTORE_PATH") ?: project.findProperty("KEYSTORE_PATH")?.toString()
val relKeyAlias = System.getenv("KEY_ALIAS") ?: project.findProperty("KEY_ALIAS")?.toString()
val relStorePass = System.getenv("KEY_STORE_PASSWORD") ?: project.findProperty("KEY_STORE_PASSWORD")?.toString()
val relKeyPass = System.getenv("KEY_PASSWORD") ?: project.findProperty("KEY_PASSWORD")?.toString()
val hasSigning = !relKeystorePath.isNullOrBlank() && File(relKeystorePath).exists()

// Native core: CI builds app/libs/libbox.aar with gomobile (sing-box) before
// assembling. When the .aar is present, the real SingBoxLibboxBridge compiles
// against it; locally (no .aar) the stub factory is used so the app still
// builds. -PEXCLUDE_LIBBOX_BRIDGE=true forces the stub (used on the first
// CI run that only builds+dumps the libbox API via javap).
val libboxAar = file("libs/libbox.aar")
val excludeLibboxBridge = !libboxAar.exists()
    || project.findProperty("EXCLUDE_LIBBOX_BRIDGE")?.toString() == "true"

android {
    namespace = "com.judgementray.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.judgementray.app"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCodeProp
        versionName = appVersionNameProp
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Per-ABI splits drive the release artifacts (arm64-v8a, armeabi-v7a,
        // universal). gomobile .aar cores must be built for BOTH ABIs
        // (docs/CORE_BUILD.md) or the per-ABI APKs will lack native libs.
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = true
        }
    }

    // Bridge source selection happens via KotlinCompile excludes below
    // (sourceSets { java.exclude() } resolves ambiguously in Kotlin DSL).

    signingConfigs {
        if (hasSigning) {
            create("release") {
                storeFile = file(relKeystorePath!!)
                storePassword = relStorePass
                keyAlias = relKeyAlias
                keyPassword = relKeyPass
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasSigning) signingConfig = signingConfigs.getByName("release")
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
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

// Exactly one createCoreBridge() factory must compile: the real libbox
// bridge when libbox.aar is present, otherwise the stub.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    if (excludeLibboxBridge) {
        exclude("**/SingBoxLibboxBridge.kt")
    } else {
        exclude("**/CoreBridgeFactoryStub.kt")
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.hilt.work)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.zxing.core)

    // Native core: sing-box libbox.aar built by gomobile (CI does this; see
    // docs/CORE_BUILD.md). Included only when present so local builds without
    // it use the stub bridge and still compile.
    if (!excludeLibboxBridge && libboxAar.exists()) {
        implementation(files(libboxAar))
    }

    testImplementation(libs.junit)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
