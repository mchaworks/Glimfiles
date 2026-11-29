plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "dev.glimfiles"
    compileSdk = 35
    defaultConfig {
        applicationId = "dev.glimfiles"; minSdk = 26; targetSdk = 35; versionCode = 1
        versionName = "0.1.0-" + (System.getenv("GITHUB_SHA")?.take(7) ?: "local")
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildTypes {
        release {
            isMinifyEnabled = true          // R8: shrink + optimise code, smaller and faster APK
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    packaging { resources.excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/versions/**") }
    lint { checkReleaseBuilds = false }
}
dependencies {
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.core:core-splashscreen:1.0.1")        // opening: system icon-grow + our logo blur-out
    implementation("org.apache.commons:commons-compress:1.26.2")   // zip, tar, gz, bz2, xz, 7z
    implementation("org.tukaani:xz:1.9")
    implementation("com.github.luben:zstd-jni:1.5.6-3@aar")         // .zst / .tar.zst (native, ships in the APK)
    implementation("net.lingala.zip4j:zip4j:2.11.5")                // encrypted zip (AES), fast zip listing
    implementation("com.github.junrar:junrar:7.5.5")                // rar (RAR4) extract
    implementation("com.github.QWEA0:liquidglass:v2.0.11")          // same real liquid glass as Glimkey
}
