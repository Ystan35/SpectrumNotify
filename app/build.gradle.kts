plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.gms.google-services")
}

android {
    namespace = "my.spectrum.notify"
    compileSdk = 34

    defaultConfig {
        applicationId = "my.spectrum.notify"
        minSdk = 26
        targetSdk = 34
        versionCode = 116
        versionName = "0.45.1"
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isDebuggable = false
            // same fixed key as debug builds, so release APKs install over existing installs
            signingConfig = signingConfigs.getByName("debug")
            // phones only: the assistant's TensorFlow Lite engine for emulators (x86) would add ~2 MB nobody uses
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    // the Robolectric tests read the bundled UM list and bus data (assets), as the app does
    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Robolectric downloads its Android jars while the tests run: from the same mirror (see settings.gradle.kts)
        unitTests.all { it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2/") }
    }
}

/** What's new: CHANGELOG.md goes into the app as an asset (whatsnew.md), so Home and Settings show the same words as the release. */
abstract class WhatsNewAsset : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val changelog: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        changelog.get().asFile.copyTo(outputDir.get().file("whatsnew.md").asFile, overwrite = true)
    }
}
val whatsNewAsset = tasks.register<WhatsNewAsset>("whatsNewAsset") {
    changelog.set(rootProject.layout.projectDirectory.file("CHANGELOG.md"))
}
androidComponents {
    onVariants { variant -> variant.sources.assets?.addGeneratedSourceDirectory(whatsNewAsset, WhatsNewAsset::outputDir) }
}

dependencies {
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    // lecturers' links open in an in-app browser tab (Custom Tabs, R12)
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("com.google.firebase:firebase-messaging:24.0.0")
    // OpenStreetMap map on the Shuttle screen (no API key; tiles from openstreetmap.org)
    implementation("org.osmdroid:osmdroid-android:6.1.20")
    // the assistant's on-device model (assets/assistant.tflite, trained in tools/assistant)
    implementation("org.tensorflow:tensorflow-lite:2.16.1")
    // Apache POI reads Office 97-2003 files (.doc, .xls, .ppt) for the reading view (R10): about 4 MB, tried on a
    // phone first (app/src/debug, PoiTrialActivity)
    implementation("org.apache.poi:poi:5.2.5")
    implementation("org.apache.poi:poi-scratchpad:5.2.5")
    // Scan pages to PDF for an assignment: Google's document scanner, run by Google Play services on the phone
    // (edges, crop, several pages; no camera permission; the scanner itself is not inside the APK)
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0")
    testImplementation("junit:junit:4.13.2")
    // android.jar only has stubs of org.json; the AI reply parser is tested on the JVM
    testImplementation("org.json:json:20240303")
    // screens-agree checks (ClassTimesAgreeTest) run the app's own code on Android's saved settings and files
    testImplementation("org.robolectric:robolectric:4.14.1")
}
