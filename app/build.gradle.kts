import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Motor mkxp-z Reworked incluido en la app (release fijada, con verificación SHA-256).
val engineArm64Url = "https://github.com/BookerRues9/mkxp-z-android-reworked/releases/download/1.0.2/mkxp-z-0.3.0-arm64-v8a-release.apk"
val engineArm64Sha = "3f330963902487ad1aebdebcc343dc4aa48991d87dec6e3cbd6d22295fe35c67"
val engineV7aUrl = "https://github.com/BookerRues9/mkxp-z-android-reworked/releases/download/1.0.2/mkxp-z-0.3.0-armeabi-v7a-release.apk"
val engineV7aSha = "edd0ea11c34ad126627d602e337962e124385aa977cdf54126053e859548bb98"

val bundledAssetsDir = layout.buildDirectory.dir("generated/bundledAssets")

android {
    namespace = "com.example.unityport"
    compileSdk = 35
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "com.example.unityport"
        minSdk = 24
        targetSdk = 35
        versionCode = 2
        versionName = "0.2"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        externalNativeBuild {
            cmake { arguments += listOf("-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON") }
        }
    }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }
    buildFeatures { compose = true }
    signingConfigs {
        // Firma de release opcional por variables de entorno (CI con secretos); sin ellas se usa la clave de depuración.
        val ks = System.getenv("UNITYPORT_KEYSTORE")?.takeIf { it.isNotBlank() }?.let(::file)?.takeIf { it.isFile }
        if (ks != null) {
            create("release") {
                storeFile = ks
                storePassword = System.getenv("UNITYPORT_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("UNITYPORT_KEY_ALIAS")
                keyPassword = System.getenv("UNITYPORT_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            // APK release más ligero: quita código y recursos que no se usan.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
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
    // android.jar, overlay.dex y el motor mkxp-z se generan en build/generated/bundledAssets.
    sourceSets.getByName("main").assets.srcDir(bundledAssetsDir)
}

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

val prepareBundledAssets by tasks.registering {
    group = "build"
    description = "Prepara android.jar, overlay/overlay.dex y el motor mkxp-z incluido en los assets."
    inputs.dir(rootProject.file("overlay"))
    inputs.property("engines", "$engineArm64Sha-$engineV7aSha")
    outputs.dir(bundledAssetsDir)
    doLast {
        val dir = bundledAssetsDir.get().asFile
        dir.mkdirs()
        val sdk = findSdkDir(rootProject.projectDir)
        val androidJar = findPlatformJar(sdk)
        val dstJar = File(dir, "android.jar")
        if (!dstJar.isFile || dstJar.length() != androidJar.length()) androidJar.copyTo(dstJar, overwrite = true)
        buildOverlayDex(rootProject.projectDir, sdk, androidJar, File(dir, "overlay/overlay.dex"))
        for (e in listOf(Triple("mkxpz-arm64.apk", engineArm64Url, engineArm64Sha),
                         Triple("mkxpz-v7a.apk", engineV7aUrl, engineV7aSha))) {
            val f = File(dir, "engine/" + e.first)
            if (!f.isFile || sha256(f) != e.third) downloadChecked(e.second, f, e.third)
        }
    }
}

tasks.configureEach {
    if (name.startsWith("pre") && name.endsWith("Build")) dependsOn(prepareBundledAssets)
}

// ---------------------------------------------------------------- helpers

fun sha256(f: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    f.inputStream().use { i ->
        val buf = ByteArray(1 shl 16); var n: Int
        while (i.read(buf).also { n = it } > 0) md.update(buf, 0, n)
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}

fun findSdkDir(root: File): File {
    val local = File(root, "local.properties")
    if (local.isFile) {
        val p = Properties()
        local.inputStream().use { p.load(it) }
        p.getProperty("sdk.dir")?.takeIf { it.isNotBlank() }?.let { return File(it) }
    }
    System.getenv("ANDROID_HOME")?.takeIf { it.isNotBlank() }?.let { return File(it) }
    System.getenv("ANDROID_SDK_ROOT")?.takeIf { it.isNotBlank() }?.let { return File(it) }
    error("No se encontró el SDK de Android: define ANDROID_HOME o sdk.dir en local.properties")
}

fun findPlatformJar(sdk: File): File {
    val platforms = File(sdk, "platforms")
    val any = platforms.listFiles()?.filter { File(it, "android.jar").isFile }?.maxByOrNull { it.name }
        ?: error("Falta una plataforma de Android en $platforms (instala platforms;android-35)")
    return File(any, "android.jar")
}

fun downloadChecked(url: String, dst: File, sha: String) {
    dst.parentFile?.mkdirs()
    val tmp = File(dst.path + ".part")
    val c = URI(url).toURL().openConnection() as HttpURLConnection
    c.connectTimeout = 20000; c.readTimeout = 180000; c.instanceFollowRedirects = true
    try {
        check(c.responseCode in 200..299) { "No se pudo descargar $url (HTTP ${c.responseCode})" }
        c.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
    } finally { c.disconnect() }
    val got = sha256(tmp)
    check(got.equals(sha, true)) { "SHA-256 incorrecto para $url: $got" }
    if (!tmp.renameTo(dst)) { tmp.copyTo(dst, overwrite = true); tmp.delete() }
}

// TASK REMOVED: Binary tools download task was causing compilation issues.
// The libzipalign.so and libaapt2.so binaries are now bundled manually in jniLibs/.
// They were extracted from lzhiyong/android-sdk-tools static releases and will work on Android devices.
// See: https://github.com/lzhiyong/android-sdk-tools

/** Compila overlay/ (Java) con javac + d8 en overlay/overlay.dex. Se omite si el dex ya está al día. */
fun buildOverlayDex(root: File, sdk: File, androidJar: File, dexOut: File) {
    val overlayDir = File(root, "overlay")
    val newest = overlayDir.walkTopDown().filter { it.isFile && it.extension == "java" }.maxOfOrNull { it.lastModified() } ?: 0L
    if (dexOut.isFile && dexOut.lastModified() >= newest) return
    dexOut.parentFile.mkdirs()
    val tmp = File(dexOut.parentFile, "overlay-tmp").apply { deleteRecursively(); mkdirs() }
    try {
        val stubOut = File(tmp, "stub").apply { mkdirs() }
        val classesOut = File(tmp, "classes").apply { mkdirs() }
        val dexTmp = File(tmp, "dex").apply { mkdirs() }
        val javaHome = File(System.getProperty("java.home"), "bin")
        val javac = listOf(File(javaHome, "javac"), File(javaHome, "javac.exe")).firstOrNull { it.isFile }?.path ?: "javac"
        fun exec(vararg cmd: String) {
            val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
            val log = p.inputStream.bufferedReader().readText()
            check(p.waitFor() == 0) { "Falló ${cmd[0]}: $log" }
        }
        val stubFile = File(overlayDir, "stub/com/unity3d/player/UnityPlayerActivity.java").path
        exec(javac, "-encoding", "UTF-8", "--release", "8", "-cp", androidJar.path, "-d", stubOut.path, stubFile)
        val srcFiles = File(overlayDir, "src").walkTopDown().filter { it.isFile && it.extension == "java" }.map { it.path }.toList()
        exec(javac, "-encoding", "UTF-8", "--release", "8",
            "-cp", androidJar.path + File.pathSeparator + stubOut.path, "-d", classesOut.path, *srcFiles.toTypedArray())
        val buildTools = File(sdk, "build-tools")
        val bt = File(buildTools, "34.0.0").takeIf { it.isDirectory }
            ?: buildTools.listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.name }
            ?: error("Falta build-tools del SDK de Android (instala build-tools;34.0.0)")
        val d8 = listOf(File(bt, "d8"), File(bt, "d8.bat")).firstOrNull { it.isFile }?.path
            ?: error("No se encontró d8 en $bt")
        val classFiles = classesOut.walkTopDown().filter { it.isFile && it.extension == "class" }.map { it.path }.toList()
        exec(d8, "--release", "--min-api", "24", "--lib", androidJar.path, "--classpath", stubOut.path,
            "--output", dexTmp.path, *classFiles.toTypedArray())
        File(dexTmp, "classes.dex").copyTo(dexOut, overwrite = true)
    } finally {
        tmp.deleteRecursively()
    }
}
