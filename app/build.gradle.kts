plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "de.rea.scanpilot"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.rcdr11.scanpilot"
        minSdk = 28
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        manifestPlaceholders["appLabel"] = "@string/app_name"
        // Test-APKs von GitHub (.github/workflows/test-apk.yml): eigene App neben der stabilen, mit fortlaufender Nummer.
        providers.gradleProperty("testbuild").orNull?.let { nummer ->
            applicationIdSuffix = ".test"
            versionCode = nummer.toInt()
            versionNameSuffix = "-test.$nummer"
            manifestPlaceholders["appLabel"] = "ScanPilot Test"
        }
    }

    // Ohne den verschlüsselten Abhängigkeitsblock, den nur Google Play lesen kann. F-Droid meldet ihn als Fehler.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Bewusst ohne Signatur: Veröffentlichte APKs signiert erst tools/release.sh. So unterscheidet sich der
            // Nachbau von F-Droid nur durch die Signatur (siehe docs/RELEASE.md).
            // Zum Ausprobieren auf dem eigenen Gerät: ./gradlew assembleRelease -Ptestsignatur
            if (providers.gradleProperty("testsignatur").isPresent) signingConfig = signingConfigs.getByName("debug")
            // Keine Git-Infos in die APK schreiben (Reproduzierbarkeit).
            vcsInfo.include = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // Ein APK je CPU-Architektur (spart ~15 MB an Tesseract-Bibliotheken) plus ein Universal-APK.
    // F-Droid erwartet genau ein APK pro Build: dort mit -Pfdroid bauen, dann entsteht nur ein APK für alle Architekturen.
    splits {
        abi {
            isEnable = !providers.gradleProperty("fdroid").isPresent
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    packaging {
        // Native Bibliotheken (Tesseract) komprimiert ablegen: kleineres APK für Download/Weitergabe.
        jniLibs {
            useLegacyPackaging = true
            // Bibliotheken unverändert übernehmen, sonst hängt das Ergebnis vom installierten NDK ab (Reproduzierbarkeit).
            keepDebugSymbols += "**/*.so"
        }
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/INDEX.LIST",
                "META-INF/*.kotlin_module",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                // Post-Quanten-Parameter von BouncyCastle; PDFBox nutzt sie nicht.
                "org/bouncycastle/pqc/**",
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("io.coil-kt:coil-compose:2.7.0")

    // Kamera (AndroidX, ohne Google-Play-Dienste); Kantenerkennung und Entzerrung sind eigener Code
    implementation("androidx.camera:camera-camera2:1.5.2")
    implementation("androidx.camera:camera-lifecycle:1.5.2")
    implementation("androidx.camera:camera-view:1.5.2")

    // Texterkennung: Tesseract (Apache 2.0), Sprachdaten liegen unter assets/tessdata
    implementation("cz.adaptech.tesseract4android:tesseract4android-openmp:4.9.0")

    // QR-Codes lesen: ZXing (Apache 2.0, reine Java-Bibliothek, keine Google-Dienste)
    implementation("com.google.zxing:core:3.5.3")

    // PDF-Erzeugung, Textebene, Verschlüsselung
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")

    // KI-Assistent
    implementation("com.anthropic:anthropic-java:2.34.0")

    implementation("androidx.security:security-crypto:1.0.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
