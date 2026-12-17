import java.net.URI
import java.util.Properties
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// k2-fsa publishes sherpa-onnx as an AAR on GitHub releases rather than to a
// Maven repository. Fetch it into app/libs/ (gitignored) before the build and
// depend on the local file.
// The pinned digest is the one GitHub publishes for the release asset: a
// changed or truncated download fails the build instead of shipping.
val sherpaOnnxVersion = "2.0.3"
val sherpaOnnxSha256 = "4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50"
val sherpaOnnxAar = layout.projectDirectory.file("libs/sherpa-onnx-$sherpaOnnxVersion.aar")

fun sha256(file: File): String =
    MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

val downloadSherpaOnnx = tasks.register("downloadSherpaOnnx") {
    group = "download"
    description = "Downloads the sherpa-onnx Android AAR from its GitHub release."
    val output = sherpaOnnxAar.asFile
    outputs.file(output)
    doLast {
        if (output.exists() && sha256(output) == sherpaOnnxSha256) {
            return@doLast
        }
        output.parentFile.mkdirs()
        val partial = File(output.parentFile, "${output.name}.part")
        val url = URI(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/" +
                "v$sherpaOnnxVersion/sherpa-onnx-$sherpaOnnxVersion.aar",
        ).toURL()
        logger.lifecycle("Downloading $url")
        url.openStream().use { input ->
            partial.outputStream().use { outputStream -> input.copyTo(outputStream) }
        }
        val actual = sha256(partial)
        if (actual != sherpaOnnxSha256) {
            partial.delete()
            throw GradleException("sherpa-onnx AAR digest mismatch: expected $sherpaOnnxSha256, got $actual")
        }
        Files.move(partial.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}

tasks.named("preBuild") {
    dependsOn(downloadSherpaOnnx)
}

fun localProperty(name: String): String? {
    for (file in listOf(rootProject.file("local.properties"), rootProject.file("../local.properties"))) {
        if (!file.exists()) continue
        val props = Properties()
        file.inputStream().use(props::load)
        props.getProperty(name)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    }
    return null
}

val cloudHubUrl = (
    providers.gradleProperty("cloudHubUrl").orNull
        ?: localProperty("cloudHubUrl")
        ?: ""
).trim().trimEnd('/')

android {
    namespace = "com.reciperepository.app"
    compileSdk = 37
    compileSdkMinor = 2
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "com.reciperepository.app"
        minSdk = 29
        targetSdk = 37
        versionCode = 7
        versionName = "0.6.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        val escapedCloudHubUrl = cloudHubUrl.replace("\\", "\\\\").replace("\"", "\\\"")
        buildConfigField("String", "CLOUD_HUB_URL", "\"$escapedCloudHubUrl\"")

        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Sideloaded only: sign with the debug key so a release build, which runs
            // Compose far smoother than a debuggable one, installs over the debug app.
            signingConfig = signingConfigs.getByName("debug")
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
        // youtubedl-android runs its Python launcher from the extracted
        // native libraries, so the legacy packaging path is required.
        jniLibs {
            useLegacyPackaging = true
        }
    }

    sourceSets {
        getByName("test") {
            // Shared merge vectors live at the repo root; build.sh mounts them at /sync.
            resources.srcDir("/sync")
            resources.srcDir("../../sync")
            resources.srcDir("$projectDir/schemas")
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.window)
    implementation(libs.androidx.material3.adaptive.layout)
    implementation(libs.androidx.material3.adaptive.navigation)

    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime.ktx)

    implementation(libs.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.tink.android)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.graphics.shapes)
    implementation(libs.mlkit.text.recognition)
    implementation(libs.mlkit.barcode)
    implementation(libs.bouncycastle)
    implementation(libs.zxing.core)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    implementation(libs.commons.compress)
    implementation(libs.youtubedl.library)

    implementation(files(sherpaOnnxAar))

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotest.property)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.room.testing)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.mockwebserver)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.mockwebserver)
}
