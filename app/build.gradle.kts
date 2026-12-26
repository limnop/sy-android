import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.sy.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sy.android"
        minSdk = 29
        targetSdk = 35
        versionCode = 5
        versionName = "0.2.0"
    }

    val signingDir = listOfNotNull(
        System.getenv("SYCLIP_SIGNING_DIR")?.let(::file),
        file("${System.getProperty("user.home")}/.local/share/syclip-signing"),
        file("/home/limnop/.local/share/syclip-signing"),
    ).firstOrNull { File(it, "release.p12").isFile && File(it, "password").isFile }

    signingConfigs {
        if (signingDir != null) {
            create("release") {
                val pass = File(signingDir, "password").readText().trim()
                storeFile = File(signingDir, "release.p12")
                storeType = "PKCS12"
                storePassword = pass
                keyAlias = "syclip"
                keyPassword = pass
            }
        }
    }

    buildTypes {
        release {
            if (signingDir != null) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            isShrinkResources = true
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

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1,versions/9/OSGI-INF/MANIFEST.MF}"
        }
    }
}

dependencies {
    implementation("com.google.zxing:core:3.5.3")
    val composeBom = platform("androidx.compose:compose-bom:2025.02.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.documentfile:documentfile:1.0.1")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Shizuku + HiddenApiBypass for silent background clipboard monitoring
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:4.3")

    testImplementation("junit:junit:4.13.2")
}
