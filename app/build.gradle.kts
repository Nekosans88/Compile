import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.example.unityport"
    compileSdk = 35
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "com.example.unityport"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        externalNativeBuild {
            cmake { arguments += listOf("-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON") }
        }
    }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }
    buildFeatures { compose = true }
    packaging {
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += listOf("**/libaapt2.so", "**/libzipalign.so")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

// Fuente Lato de respaldo para juegos Ren'Py (licencia OFL). Se descarga al compilar si falta.
val latoFont = layout.projectDirectory.file("src/main/assets/lato.ttf").asFile
val latoLicense = layout.projectDirectory.file("src/main/assets/lato-OFL.txt").asFile
val fetchLato by tasks.registering {
    description = "Descarga Lato-Regular.ttf y su licencia si faltan"
    outputs.files(latoFont, latoLicense)
    doLast {
        latoFont.parentFile.mkdirs()
        if (!latoFont.exists()) {
            URI("https://github.com/google/fonts/raw/main/ofl/lato/Lato-Regular.ttf").toURL().openStream()
                .use { i -> latoFont.outputStream().use { o -> i.copyTo(o) } }
        }
        if (!latoLicense.exists()) {
            URI("https://raw.githubusercontent.com/google/fonts/main/ofl/lato/OFL.txt").toURL().openStream()
                .use { i -> latoLicense.outputStream().use { o -> i.copyTo(o) } }
        }
    }
}
tasks.matching { it.name == "preBuild" || (it.name.startsWith("merge") && it.name.endsWith("Assets")) }
    .configureEach { dependsOn(fetchLato) }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.android.tools.build:apksig:8.7.3")
    implementation("org.apache.commons:commons-compress:1.27.1")
}
