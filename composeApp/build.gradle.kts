import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File
import java.util.Properties

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

fun gitOutput(vararg args: String): String? = try {
    val process = ProcessBuilder(listOf("git") + args)
        .directory(rootProject.projectDir)
        .redirectErrorStream(true)
        .start()
    val out = process.inputStream.bufferedReader().readText().trim()
    process.waitFor()
    if (process.exitValue() == 0) out.takeIf { it.isNotEmpty() } else null
} catch (_: Throwable) {
    null
}

val appVersion = (project.findProperty("appVersion") as String?)?.takeIf { it.isNotBlank() }
    ?: gitOutput("describe", "--tags", "--abbrev=0")
    ?: "dev"
val shortHash = gitOutput("rev-parse", "--short", "HEAD") ?: ""
val numericVersion = Regex("(\\d+\\.\\d+\\.\\d+)").find(appVersion)?.groupValues?.get(1) ?: "0.1.0"

// Small generated constants shared by Android and desktop entry points.
val buildInfoDir = layout.buildDirectory.dir("generated/buildinfo/kotlin").get().asFile
run {
    val dir = File(buildInfoDir, "gr/molibi/app")
    dir.mkdirs()
    File(dir, "BuildInfo.kt").writeText(
        """
        package gr.molibi.app

        object BuildInfo {
            const val version: String = "$appVersion"
            const val shortHash: String = "$shortHash"
        }
        """.trimIndent() + "\n",
    )
}

kotlin {
    androidTarget {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    jvm("desktop") {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    sourceSets {
        val jvmCommonMain by creating {
            dependsOn(commonMain.get())
            kotlin.srcDir(buildInfoDir)
            dependencies {
                implementation(compose.runtime)
                implementation(compose.foundation)
                implementation(compose.ui)
                implementation("org.jetbrains.compose.material3:material3:1.9.0")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
                implementation(project(":core"))
                implementation(project(":libs:speech-core"))
                implementation(project(":libs:speech-stt"))
                implementation(project(":libs:speech-tts"))
            }
        }
        val androidMain by getting {
            dependsOn(jvmCommonMain)
            dependencies {
                implementation("androidx.activity:activity-compose:1.9.3")
                implementation("androidx.core:core-ktx:1.15.0")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
            }
        }
        val desktopMain by getting {
            dependsOn(jvmCommonMain)
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
            }
        }
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}

android {
    namespace = "gr.molibi.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "gr.molibi.editor"
        minSdk = 29
        targetSdk = 36
        versionCode = numericVersion.split(".").let { parts ->
            (parts.getOrNull(0)?.toIntOrNull() ?: 0) * 10000 +
                (parts.getOrNull(1)?.toIntOrNull() ?: 1) * 100 +
                (parts.getOrNull(2)?.toIntOrNull() ?: 0)
        }
        versionName = appVersion.removePrefix("v")
        ndk { abiFilters += "arm64-v8a" }
    }

    sourceSets.getByName("main") {
        manifest.srcFile("src/androidMain/AndroidManifest.xml")
        res.srcDirs("src/androidMain/res")
        assets.srcDirs("../resources/common")
        jniLibs.srcDir("../speech/stt/build/generated/jniLibs")
    }

    signingConfigs {
        create("release") {
            // Release signing key: environment variables (CI) take precedence,
            // then ~/.molibi/keystore.properties, then the debug keystore fallback.
            val props = Properties()
            val propsFile = File(System.getProperty("user.home"), ".molibi/keystore.properties")
            if (propsFile.isFile) propsFile.inputStream().use { props.load(it) }
            fun value(envName: String, propName: String): String? =
                System.getenv(envName)?.takeIf { it.isNotBlank() }
                    ?: props.getProperty(propName)?.takeIf { it.isNotBlank() }
            val keystorePath = value("MOLIBI_KEYSTORE", "storeFile")
            if (keystorePath != null && File(keystorePath).isFile) {
                storeFile = File(keystorePath)
                storePassword = value("MOLIBI_KEYSTORE_PASSWORD", "storePassword")
                keyAlias = value("MOLIBI_KEY_ALIAS", "keyAlias")
                keyPassword = value("MOLIBI_KEY_PASSWORD", "keyPassword")
            } else {
                val debugKeystore = File(System.getProperty("user.home"), ".android/debug.keystore")
                if (debugKeystore.isFile) {
                    storeFile = debugKeystore
                    storePassword = "android"
                    keyAlias = "androiddebugkey"
                    keyPassword = "android"
                }
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        jniLibs { useLegacyPackaging = false }
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
}

tasks.matching { it.name == "preBuild" || it.name == "preReleaseBuild" }.configureEach {
    dependsOn(":libs:speech-stt:buildNativeAndroid")
}

compose.desktop {
    application {
        mainClass = "gr.molibi.app.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Deb, TargetFormat.Msi)
            packageName = "Molibi"
            packageVersion = numericVersion
            description = "μολύβι (Molibi) — distraction-free prose editor with offline Cohere STT and Supertonic TTS"
            vendor = "Tasos Kleisas"
            modules("java.desktop", "java.instrument", "java.logging", "jdk.unsupported")
            appResourcesRootDir.set(project.layout.projectDirectory.dir("../resources"))
            linux {
                packageName = "molibi"
                shortcut = true
                menuGroup = "Office"
                iconFile.set(project.file("../resources/common/icon.png"))
            }
            windows {
                packageName = "Molibi"
                menuGroup = "Molibi"
                shortcut = true
                dirChooser = true
                iconFile.set(project.file("../resources/common/icon.ico"))
                upgradeUuid = "4f0293b0-5c5b-4e6a-9c4f-8d4c1ef9b0a7"
            }
        }
    }
}

tasks.matching { it.name == "run" }.configureEach {
    if (this is JavaExec) {
        workingDir = rootProject.projectDir
        jvmArgs("-Xmx3g")
    }
}
