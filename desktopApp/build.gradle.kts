import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.addAll("-nowarn", "-Xsuppress-version-warnings")
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(project(":sharedUi"))
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.material3:material3:1.7.3")
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.0.4")
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.26.3")
}

val appBuildNumber = providers.gradleProperty("appBuildNumber").orNull?.toIntOrNull()
    ?.coerceIn(0, 9999) ?: 0

compose.desktop {
    application {
        mainClass = "com.music.streamx.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.AppImage, TargetFormat.Exe)
            packageName = "StreamX"
            packageVersion = "1.8.$appBuildNumber"
            description = "Minimal StreamX music player and Listen Together client"
            vendor = "shadowskytech"
            includeAllModules = true
            if (project.file("resources").exists()) {
                appResourcesRootDir.set(project.layout.projectDirectory.dir("resources"))
            }
            linux {
                menuGroup = "AudioVideo"
                appCategory = "AudioVideo"
            }
            windows {
                menuGroup = "StreamX"
                shortcut = true
                perUserInstall = true
            }
        }
    }
}
