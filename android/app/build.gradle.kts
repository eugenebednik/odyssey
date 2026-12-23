import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Build-time settings, the Android twin of ios/Config.xcconfig: copy odyssey.example.properties
// to odyssey.properties (gitignored) and fill it in. An environment variable of the same name in
// upper case (ODYSSEY_API_BASE_URL…) wins, which is how CI passes them.
val odyssey = Properties().apply {
    val file = rootProject.file("odyssey.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

fun setting(name: String, fallback: String = ""): String {
    val env = "ODYSSEY_" + name.replace(Regex("([a-z])([A-Z])"), "$1_$2").uppercase()
    return (providers.environmentVariable(env).orNull ?: odyssey.getProperty(name) ?: fallback).trim()
}

fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "com.eugenebednik.odyssey"
    // Compose 1.13 needs the 37.1 APIs or later to compile against. targetSdk is separate.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.eugenebednik.odyssey"
        minSdk = 26
        targetSdk = 36
        versionCode = setting("versionCode", "1").toInt()
        versionName = setting("versionName", "1.0.0")

        // Test builds: the emulator reaches the Mac's localhost at 10.0.2.2. Release builds use
        // releaseApiBaseUrl instead (below), so a build for Play cannot point at a laptop.
        buildConfigField("String", "API_BASE_URL", quoted(setting("apiBaseUrl", "http://10.0.2.2:8080")))
        // The web OAuth client: Credential Manager asks Google for an ID token addressed to it,
        // and the API checks that audience. Public by design, like the iPhone's client ID.
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", quoted(setting("googleWebClientId")))
        // Apple's name for the website: Android signs in with Apple through the same page in the
        // browser, so it is one account here and there. Public as well.
        buildConfigField("String", "APPLE_SERVICES_ID", quoted(setting("appleServicesId", "com.eugenebednik.odyssey.web")))
        // Empty means the built-in placeholder map, as on the iPhone.
        manifestPlaceholders["mapsApiKey"] = setting("mapsApiKey")
        buildConfigField("boolean", "HAS_MAPS_KEY", setting("mapsApiKey").isNotEmpty().toString())
    }

    signingConfigs {
        // The upload key. Play re-signs the app with its own key, which is the one the website's
        // assetlinks.json names. Absent on CI and on a fresh clone: release builds come out
        // unsigned, which is fine for anything but an upload.
        val store = setting("uploadStoreFile")
        if (store.isNotEmpty()) {
            create("upload") {
                storeFile = file(store)
                storePassword = setting("uploadStorePassword")
                keyAlias = setting("uploadKeyAlias", "upload")
                keyPassword = setting("uploadKeyPassword")
            }
        }
    }

    buildTypes {
        release {
            // The live API, the same one the iPhone app uses.
            buildConfigField("String", "API_BASE_URL", quoted(setting("releaseApiBaseUrl", "https://odyssey-planner-api.fly.dev")))
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("upload")?.let { signingConfig = it }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        // The tests show the real screens on the JVM: no emulator, no device.
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.maxHeapSize = "2g"
                // With -PscreenPictures=<folder> the tests also save a picture of each screen there.
                providers.gradleProperty("screenPictures").orNull?.let { folder ->
                    it.systemProperty("screenPictures", folder)
                    it.systemProperty("roborazzi.test.record", "true")
                }
            }
        }
    }

    lint {
        warningsAsErrors = false
        abortOnError = true
        checkDependencies = true
        // Versions are bumped on their own schedule by Dependabot, not by a failing lint.
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)

    implementation(libs.credentials)
    implementation(libs.credentials.play.services)
    implementation(libs.googleid)
    implementation(libs.maps.compose)
    implementation(libs.play.services.location)
    implementation(libs.browser)
    // The app is compiled against the version it ships with, and not against a far older one that
    // cannot take the answers of the phone's own menus.
    constraints { implementation(libs.fragment) }

    // JUnit 4: the runner Android's unit-test tasks use without extra set-up.
    testImplementation(kotlin("test-junit"))
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
}
