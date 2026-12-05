import java.io.File

plugins {
    id("com.android.application")
}

val versionFile = rootProject.file("../VERSION")
val rawVersion = if (versionFile.exists()) versionFile.readText().trim() else "1.1.0"

fun computeVersionCode(ver: String): Int {
    val m = Regex("""^(\d+)\.(\d+)\.(\d+)(?:-r(\d+))?""").find(ver) ?: return 1
    val major = m.groupValues[1].toIntOrNull() ?: 1
    val minor = m.groupValues[2].toIntOrNull() ?: 0
    val patch = m.groupValues[3].toIntOrNull() ?: 0
    val rev = if (m.groupValues[4].isNotEmpty()) (m.groupValues[4].toIntOrNull() ?: 0) else 99
    return major * 1000000 + minor * 10000 + patch * 100 + rev
}

android {
    namespace = "com.halfkite.kwifi"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.halfkite.kwifi"
        minSdk = 26
        targetSdk = 35
        versionCode = computeVersionCode(rawVersion)
        versionName = rawVersion
    }

    buildFeatures {
        aidl = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        val ksPath = System.getenv("KWIFI_KEYSTORE_PATH")
        if (!ksPath.isNullOrBlank() && File(ksPath).exists()) {
            create("releaseCustom") {
                storeFile = File(ksPath)
                storePassword = System.getenv("KWIFI_KEYSTORE_PASSWORD") ?: ""
                keyAlias = System.getenv("KWIFI_KEY_ALIAS") ?: ""
                keyPassword = System.getenv("KWIFI_KEY_PASSWORD") ?: ""
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val custom = signingConfigs.findByName("releaseCustom")
            signingConfig = custom ?: signingConfigs.getByName("debug")
        }
        debug {
            isMinifyEnabled = false
        }
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/*.version",
                "META-INF/*.kotlin_module",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "kotlin/**",
                "DebugProbesKt.bin"
            )
        }
    }
}

dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    testImplementation("junit:junit:4.13.2")
}
