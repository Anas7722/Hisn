import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val litertVersion = "2.5.0"
val litertJniDir = layout.buildDirectory.dir("generated/litert-jniLibs")
val litertSoFile = litertJniDir.map { it.file("arm64-v8a/libLiteRt.so") }
val litertGpuSoFile = litertJniDir.map { it.file("arm64-v8a/libLiteRtClGlAccelerator.so") }

val litertAarConfig = configurations.create("litertNativeAar") {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}

val litertGpuAarConfig = configurations.create("litertGpuNativeAar") {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}

dependencies {
    // Resolve AARs purely to extract native C++ shared libraries (zero Kotlin wrapper bloat).
    litertAarConfig("com.google.ai.edge.litert:litert:$litertVersion@aar")
    litertGpuAarConfig("com.google.ai.edge.litert:litert-gpu:$litertVersion@aar")

    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
}

fun extractSo(aarFile: java.io.File, entryName: String, outFile: java.io.File) {
    outFile.parentFile.mkdirs()
    val tmpFile = java.io.File(outFile.parentFile, "${outFile.name}.tmp")
    ZipFile(aarFile).use { zip ->
        val entry = zip.getEntry(entryName)
            ?: error("Missing $entryName inside ${aarFile.name}")
        zip.getInputStream(entry).use { input ->
            tmpFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }
    }
    try {
        Files.move(
            tmpFile.toPath(),
            outFile.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE
        )
    } catch (_: Exception) {
        Files.move(tmpFile.toPath(), outFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}

val extractLiteRtNativeLibs = tasks.register("extractLiteRtNativeLibs") {
    inputs.files(litertAarConfig, litertGpuAarConfig)
    outputs.files(litertSoFile, litertGpuSoFile)
    doLast {
        extractSo(litertAarConfig.singleFile, "jni/arm64-v8a/libLiteRt.so", litertSoFile.get().asFile)
        extractSo(
            litertGpuAarConfig.singleFile,
            "jni/arm64-v8a/libLiteRtClGlAccelerator.so",
            litertGpuSoFile.get().asFile
        )
    }
}

android {
    namespace = "com.hisn.app"
    compileSdk = 35
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "com.hisn.app"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++20", "-O2", "-Wall", "-Wextra", "-fno-rtti")
                arguments += listOf(
                    "-DANDROID_STL=c++_shared",
                    "-DHISN_WITH_LITERT=ON",
                    "-DLITERT_LIB_PATH=${litertSoFile.get().asFile.absolutePath.replace('\\', '/')}"
                )
            }
        }
    }

    sourceSets {
        getByName("main") {
            jniLibs.srcDir(litertJniDir)
        }
    }

    buildFeatures {
        compose = true
    }

    externalNativeBuild {
        cmake {
            path = file("../engine/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

tasks.named("preBuild") {
    dependsOn(extractLiteRtNativeLibs)
}
