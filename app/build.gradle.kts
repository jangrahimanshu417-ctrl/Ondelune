import java.io.File as JFile
import java.net.URI as JUri
import java.net.URLConnection as JConn
import java.io.InputStream as JIn
import java.io.OutputStream as JOut

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.ondelune.player"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.ondelune.player"
        minSdk = 34
        targetSdk = 35
        versionCode = 71 // v2.16.0 (journey audit: background audit/mood + reports, crate default view, car speed, backup merge, fold flashes)
        versionName = "2.16.0" // v2.16.0

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
        jniLibs {
            pickFirsts += "**/libc++_shared.so"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.window:window:1.3.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("androidx.media3:media3-exoplayer:1.5.0")

    implementation("androidx.media3:media3-extractor:1.5.0") // 2.15.0: ReplayGain tags
    // FFmpeg audio decoders built for Media3 1.5.0 (Jellyfin, Maven Central): exact float output for Direct.
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.5.0+1")
    implementation("androidx.media3:media3-session:1.5.0")
    implementation("androidx.media3:media3-common:1.5.0")
    // v2.14.0: CarConnection (is Android Auto projecting?) for resume on car start; no templates/car UI are used.
    implementation("androidx.car.app:app:1.4.0")
    implementation("com.google.guava:guava:33.3.1-android")

    implementation("androidx.work:work-runtime-ktx:2.10.0")
}

// v2.3.0: bundle the rooms' and the Recap's open-licence typefaces (SIL OFL, Google Fonts) into the app at build
// time, so the real Cormorant Garamond / Jost / Playfair / IM Fell / Caveat are there from the first launch, offline.
// The build machine downloads them; a failed download only logs a warning (the app then fetches them at runtime).
val ondeluneFonts = tasks.register("ondeluneFetchFonts") {
    val fontDir = file("src/main/assets/fonts")
    doLast {
        fontDir.mkdirs()
        val base = "https://raw.githubusercontent.com/google/fonts/main/ofl/"
        val wanted = listOf(
            "CormorantGaramond.ttf" to "cormorantgaramond/CormorantGaramond%5Bwght%5D.ttf",
            "CormorantGaramond-Italic.ttf" to "cormorantgaramond/CormorantGaramond-Italic%5Bwght%5D.ttf",
            "Jost.ttf" to "jost/Jost%5Bwght%5D.ttf",
            "PlayfairDisplay.ttf" to "playfairdisplay/PlayfairDisplay%5Bwght%5D.ttf",
            "PlayfairDisplay-Italic.ttf" to "playfairdisplay/PlayfairDisplay-Italic%5Bwght%5D.ttf",
            "IMFellEnglish.ttf" to "imfellenglish/IMFeENrm28P.ttf",
            "IMFellEnglish-Italic.ttf" to "imfellenglish/IMFeENit28P.ttf",
            "Caveat.ttf" to "caveat/Caveat%5Bwght%5D.ttf",
        )
        for ((name, rel) in wanted) {
            val dest = JFile(fontDir, name)
            if (dest.length() > 10_000L) continue
            try {
                val conn: JConn = JUri(base + rel).toURL().openConnection()
                conn.connectTimeout = 15_000
                conn.readTimeout = 60_000
                val part: JFile = JFile(fontDir, "$name.part")
                conn.getInputStream().use { input: JIn -> part.outputStream().use { out: JOut -> input.copyTo(out) } }
                if (part.length() < 10_000L) {
                    part.delete()
                    logger.warn("Ondelune: font $name looked wrong and was skipped")
                } else {
                    dest.delete()
                    part.renameTo(dest)
                }
            } catch (e: Exception) {
                JFile(fontDir, "$name.part").delete()
                logger.warn("Ondelune: font $name not bundled (${e.message}); the app will fetch it at runtime")
            }
        }
    }
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(ondeluneFonts) }
