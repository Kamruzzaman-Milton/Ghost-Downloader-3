import java.util.Base64
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.example"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.aistudio.ghostdownloader.kxmpzq"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "3.8.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("debugConfig") {
            storeFile = file("${rootDir}/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        create("release") {
            storeFile = file("${rootDir}/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            signingConfig = signingConfigs.getByName("debugConfig")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.okhttp)
}

abstract class SyncPersistentKeystoreTask : DefaultTask() {
    @get:InputFile
    abstract val sourceBase64File: RegularFileProperty

    @get:OutputFile
    abstract val targetKeystoreFile: RegularFileProperty

    @get:Optional
    @get:OutputFile
    abstract val targetRootBase64File: RegularFileProperty

    @TaskAction
    fun sync() {
        val rawBase64 = sourceBase64File.get().asFile.readText(Charsets.UTF_8).trim()
        if (rawBase64.isEmpty()) {
            throw GradleException(
                "Persistent keystore Base64 source is empty: ${sourceBase64File.get().asFile.absolutePath}"
            )
        }

        val decodedBytes = try {
            Base64.getMimeDecoder().decode(rawBase64)
        } catch (e: IllegalArgumentException) {
            throw GradleException(
                "Invalid Base64 content in keystore source: ${sourceBase64File.get().asFile.absolutePath}",
                e
            )
        }

        val keystoreFile = targetKeystoreFile.get().asFile
        keystoreFile.parentFile?.mkdirs()
        if (!keystoreFile.exists() || !keystoreFile.readBytes().contentEquals(decodedBytes)) {
            keystoreFile.writeBytes(decodedBytes)
        }

        if (targetRootBase64File.isPresent) {
            val normalizedBase64 = rawBase64.replace("\\s+".toRegex(), "") + "\n"
            val rootBase64File = targetRootBase64File.get().asFile
            rootBase64File.parentFile?.mkdirs()
            if (!rootBase64File.exists() || rootBase64File.readText(Charsets.UTF_8) != normalizedBase64) {
                rootBase64File.writeText(normalizedBase64, Charsets.UTF_8)
            }
        }
    }
}

val persistentKeystoreBase64 = layout.projectDirectory.file("signing/persistent-debug.keystore.base64")
val rootKeystoreFile = rootProject.layout.projectDirectory.file("debug.keystore")
val rootBase64File = rootProject.layout.projectDirectory.file("debug.keystore.base64")

val syncPersistentKeystore = tasks.register<SyncPersistentKeystoreTask>("syncPersistentKeystore") {
    val persistentFile = persistentKeystoreBase64.asFile
    val hasPersistentKeystore = persistentFile.exists() && persistentFile.readText(Charsets.UTF_8).isNotBlank()
    if (hasPersistentKeystore) {
        sourceBase64File.set(persistentKeystoreBase64)
        targetRootBase64File.set(rootBase64File)
    } else {
        sourceBase64File.set(rootBase64File)
    }
    targetKeystoreFile.set(rootKeystoreFile)
}

tasks.matching { it.name == "preBuild" || it.name == "validateSigningDebug" || it.name == "packageDebug" }
    .configureEach { dependsOn(syncPersistentKeystore) }
