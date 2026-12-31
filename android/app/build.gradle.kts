import java.io.FileInputStream
import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
if (keystorePropertiesFile.exists()) {
    FileInputStream(keystorePropertiesFile).use { keystoreProperties.load(it) }
}

android {
    namespace = "com.tgplusdrive.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.tgplusdrive.app"
        minSdk = 23
        targetSdk = 36
        versionCode = 14
        versionName = "1.4.7"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        create("release") {
            if (keystorePropertiesFile.exists()) {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86_64")
            isUniversalApk = true
        }
    }

    /** Las librerías nativas (TDLib) se colocan en jniLibs por ABI. */
    sourceSets["main"].jniLibs.srcDirs("src/main/jniLibs")

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // libVLC trae lib/x86 en su AAR, pero TDLib no se compila para x86.
        // Sin esta exclusión el APK universal anuncia soporte x86 y fallaría al cargar TDLib.
        jniLibs.excludes += "lib/x86/**"
        jniLibs.useLegacyPackaging = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.09.00")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    /** Genera el QR del login (mismo dato que muestra el PC). */
    implementation("com.google.zxing:core:3.5.3")
    /** Visor/editor de PDF: texto, formularios, anotaciones y páginas (Apache 2.0). */
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    /** Reproductor de video/audio con streaming HTTP por rangos (paridad con mpv del PC). */
    implementation("org.videolan.android:libvlc-all:3.6.2")
    /** Subidas y respaldo automático en segundo plano (WorkManager + notificación). */
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
