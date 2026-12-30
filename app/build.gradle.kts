plugins {
    id("com.android.application") version "8.10.1"
    id("org.jetbrains.kotlin.android") version "2.5.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
}
val appVersion = rootProject.file("version.txt").readText().trim()
val shrink = System.getenv("SHRINK") != "false"
val abi = System.getenv("ABI")?.takeIf { it.isNotEmpty() } ?: "arm64-v8a"
val newpipe = System.getenv("NEWPIPE")?.takeIf { it.isNotEmpty() } ?: "v0.27.2"
android {
    namespace = "com.blazeftl.grabber"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.blazeftl.grabber"
        minSdk = 30
        targetSdk = 35
        versionCode = appVersion.split(".").fold(0) { code, part -> code * 10 + part.toInt() }
        versionName = appVersion
        buildConfigField("String", "NEWPIPE", "\"$newpipe\"")
        buildConfigField("String", "ABI", "\"$abi\"")
        ndk { abiFilters += abi }
        if (shrink) resourceConfigurations += "en"
    }
    signingConfigs { create("ci") {
        storeFile = rootProject.file("ci.keystore")
        storePassword = "android"; keyAlias = "ci"; keyPassword = "android"
    } }
    buildTypes { release {
        signingConfig = signingConfigs.getByName("ci")
        isMinifyEnabled = shrink
        isShrinkResources = shrink
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    } }
    dependenciesInfo { includeInApk = false; includeInBundle = false }
    compileOptions { isCoreLibraryDesugaringEnabled = true; sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { compose = true; buildConfig = true }
    lint { checkReleaseBuilds = false }
    packaging {
        jniLibs { useLegacyPackaging = true }
        resources { excludes += setOf("kotlin/**", "DebugProbesKt.bin", "META-INF/*.version") }
    }
    androidResources { ignoreAssetsPattern = "!.svn:!.git:.*:!CVS:!thumbs.db:!picasa.ini:!*~" }
}
kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
dependencies {
    implementation(if (newpipe.endsWith("-SNAPSHOT")) "net.newpipe:extractor:$newpipe" else "com.github.TeamNewPipe:NewPipeExtractor:$newpipe")
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("androidx.media3:media3-muxer:1.8.0")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("org.mozilla.geckoview:geckoview-$abi:140.+")
}
