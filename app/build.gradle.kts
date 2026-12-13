import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val versionProps = Properties().apply { rootProject.file("version.properties").inputStream().use { load(it) } }

android {
    // Tesseract language data is read straight from the APK, so it must not be compressed.
    androidResources { noCompress += "traineddata" }
    namespace = "com.example.receiptlocker"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.unpiloted0852.receiptlocker"
        minSdk = 26
        targetSdk = 36
        val name = versionProps.getProperty("VERSION_NAME")
        versionCode = name.split('.').map { it.toInt() }.let { (a, b, c) -> a * 10000 + b * 100 + c }
        versionName = name
        buildConfigField("String", "REPO_URL", "\"https://github.com/Unpiloted0852/ReceiptLocker\"")
        buildConfigField("String", "UPDATE_REPO", "\"Unpiloted0852/ReceiptLocker\"")
        buildConfigField("boolean", "UPDATES_ENABLED", "true")
        buildConfigField("String", "DONATE_URL", "\"https://ko-fi.com/unpiloted0852\"")
        resValue("string", "app_name", "Receipt Locker")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Phones are 64-bit ARM. x86_64 is only for the emulator: debug builds, or -PwithX86.
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    signingConfigs {
        create("release") {
            val storeFilePath = providers.gradleProperty("RECEIPTLOCKER_STORE_FILE").orNull
            if (storeFilePath != null) {
                storeFile = file(storeFilePath)
                storePassword = providers.gradleProperty("RECEIPTLOCKER_STORE_PASSWORD").get()
                keyAlias = providers.gradleProperty("RECEIPTLOCKER_KEY_ALIAS").get()
                keyPassword = providers.gradleProperty("RECEIPTLOCKER_KEY_PASSWORD").get()
            }
        }
    }

    buildTypes {
        debug {
            ndk { abiFilters += listOf("x86_64") }
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            resValue("string", "app_name", "Receipt Locker debug")
            buildConfigField("boolean", "UPDATES_ENABLED", "false")
        }
        release {
            if (providers.gradleProperty("RECEIPTLOCKER_STORE_FILE").isPresent) {
                signingConfig = signingConfigs.getByName("release")
            }
            if (providers.gradleProperty("withX86").isPresent) ndk { abiFilters += listOf("x86_64") }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures { compose = true; buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation(platform("androidx.compose:compose-bom:2025.11.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.exifinterface:exifinterface:1.4.1")

    // Camera for scanning pages (photos, full resolution).
    val camerax = "1.5.1"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")

    // Page edge detection, perspective correction, image clean-up.
    implementation("org.opencv:opencv:4.12.0")

    // Text recognition (Tesseract), entirely on the phone. Language data in assets/tessdata.
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.9.0")
    // The document scanner (page outline, auto-capture, cropping) runs on the phone.
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
