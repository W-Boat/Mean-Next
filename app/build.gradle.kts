plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

java { toolchain { languageVersion = JavaLanguageVersion.of(25) } }
android {
    namespace = "io.github.wboat.mean.next"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "io.github.wboat.mean.next"
        minSdk = 34
        targetSdk = 37
        versionCode = 7
        versionName = "0.4.0"
    }
    // Optional, owner-managed QA certificate. Fail closed on partial configuration.
    val qa = listOf("MEAN_TEST_STORE", "MEAN_TEST_PASSWORD", "MEAN_TEST_ALIAS", "MEAN_TEST_KEY_PASSWORD")
        .map { providers.environmentVariable(it).orNull.orEmpty() }
    if (qa.any { it.isNotEmpty() }) {
        require(qa.all { it.isNotBlank() }) { "Incomplete Mean test signing configuration" }
        signingConfigs.getByName("debug") {
            storeFile = file(qa[0])
            storePassword = qa[1]
            keyAlias = qa[2]
            keyPassword = qa[3]
        }
    }
    buildTypes {
        create("performance") {
            initWith(getByName("release"))
            applicationIdSuffix = ".performance"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
            isDebuggable = false
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "performance.pro")
        }
    }
    buildFeatures { compose = true }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

dependencies {
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.compose.ui:ui:1.10.0")
    implementation("androidx.compose.foundation:foundation:1.10.0")
    implementation("androidx.compose.material3:material3:1.4.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.jsoup:jsoup:1.21.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20260814")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core-ktx:1.7.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
}
