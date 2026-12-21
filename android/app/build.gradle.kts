import java.util.Properties
import java.io.FileInputStream

plugins {
    id("com.android.application")
    id("kotlin-android")
    // The Flutter Gradle Plugin must be applied after the Android and Kotlin Gradle plugins.
    id("dev.flutter.flutter-gradle-plugin")
}

// Direct Flutter builds also need the revision displayed in About.
val rawDartDefines = providers.exec {
    workingDir(rootProject.projectDir.parentFile)
    commandLine(
        "bash",
        "scripts/flutter_git_commit.sh",
        project.findProperty("dart-defines")?.toString().orEmpty(),
    )
}.standardOutput.asText.get().trim()
project.extensions.extraProperties["dart-defines"] = rawDartDefines

// Flutter reads this when configuring variant tasks, after this build script.
// Keep release AOT debug data outside libapp.so; explicit paths and size analysis take precedence.
if (!project.hasProperty("split-debug-info") && !project.hasProperty("code-size-directory")) {
    project.extensions.extraProperties["split-debug-info"] =
        rootProject.file("../build/symbols/android").absolutePath
}

val keystorePropertiesFile = rootProject.file("key.properties")
val keystoreProperties = Properties()
if (keystorePropertiesFile.exists()) {
    keystoreProperties.load(FileInputStream(keystorePropertiesFile))
}

val rustBackendDir = rootProject.file("../rust_backend")
val dolbyDecoderDir = layout.buildDirectory.dir("generated/dolbyDecoder")
// Mornye ships a single arm64-v8a APK.
val rustAndroidAbis = listOf("arm64-v8a")
// Flutter sets this only for `flutter build apk --split-per-abi`.
val splitPerAbi = project.findProperty("split-per-abi")?.toString()?.toBoolean() ?: false

// The Flutter plugin compiles for the platforms in `-Ptarget-platform`
// (default: arm, arm64, x64). Arm64 is the only supported target, so any
// other request, including the Flutter tool default, is refused.
val requestedFlutterTargets = project.findProperty("target-platform")?.toString()
if (requestedFlutterTargets != "android-arm64") {
    throw GradleException(
        "Only arm64-v8a is supported; pass --target-platform android-arm64 " +
            "(got '${requestedFlutterTargets ?: "default"}'). " +
            "Use scripts/build_android.sh for release builds.",
    )
}

android {
    namespace = "com.zarz.mornye"
    compileSdk = 37
    ndkVersion = "30.0.16248370"

    androidResources {
        // Keep only Android resources for Mornye's active UI locales.
        localeFilters += listOf(
            "en",
            "ko",
            "fr",
            "es",
            "es-rES",
            "de",
            "uk",
            "ru",
            "tr",
            "id",
            "in",
            "pt",
            "pt-rPT",
            "ja",
            "vi",
            "zh",
            "zh-rCN",
        )
    }

    buildFeatures {
        buildConfig = true
    }
    packaging {
        resources {
            excludes += setOf(
                "DebugProbesKt.bin",
                "kotlin-tooling-metadata.json",
                "kotlin/**/*.kotlin_builtins",
                "META-INF/*.version",
                "META-INF/version-control-info.textproto",
                "META-INF/com/android/build/gradle/app-metadata.properties",
            )
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "4.1.2"
        }
    }

    sourceSets.getByName("main") {
        java.srcDir(dolbyDecoderDir.get().dir("java").asFile)
        jniLibs.srcDir(dolbyDecoderDir.get().dir("jni").asFile)
        java.srcDir("src/rust/kotlin")
        java.srcDir(rustBackendDir.resolve("target/bindings/kotlin"))
        jniLibs.srcDir(rustBackendDir.resolve("target/android/jniLibs"))
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_25
        targetCompatibility = JavaVersion.VERSION_25
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_25)
        }
    }

    signingConfigs {
        if (keystorePropertiesFile.exists()) {
            create("release") {
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
                // V4 lives in a separate .apk.idsig file used for
                // `adb install --incremental`; the APK itself is unchanged.
                enableV4Signing = true
            }
        }
    }

    defaultConfig {
        applicationId = "com.zarz.mornye"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        minSdk = flutter.minSdkVersion
        targetSdk = 37
        versionCode = flutter.versionCode
        versionName = flutter.versionName
        multiDexEnabled = true
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DANDROID_STL=c++_static",
                    // Oboe's minimum predates the policies removed in CMake 4.
                    "-DCMAKE_POLICY_VERSION_MINIMUM=3.5",
                )
            }
        }

        // Gradle rejects ndk abiFilters next to ABI splits, so exactly one of
        // them narrows the build. The mode follows Flutter's `split-per-abi`
        // property (set by `flutter build apk --split-per-abi`), never the
        // task names: with it, the splits below produce one arm64 APK; without
        // it (plain APK, AAB, direct Gradle), this filter replaces the one the
        // Flutter plugin adds for all of its ABIs.
        if (!splitPerAbi) {
            ndk {
                abiFilters.clear()
                abiFilters += rustAndroidAbis
            }
        }
    }

    buildTypes {
        getByName("debug") {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            ndk {
                debugSymbolLevel = "FULL"
            }
        }

        getByName("profile") {
            ndk {
                debugSymbolLevel = "FULL"
            }
        }

        release {
            // For local builds: use release signing if key.properties exists
            // For CI builds: APK is signed by GitHub Action after build
            signingConfig = if (keystorePropertiesFile.exists()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            ndk {
                debugSymbolLevel = "FULL"
            }
        }
    }

    splits {
        abi {
            isEnable = splitPerAbi
            reset()
            include(*rustAndroidAbis.toTypedArray())
            isUniversalApk = false
        }
    }
}

val buildRustBackend = tasks.register<Exec>("buildRustBackend") {
    workingDir(rootProject.projectDir.parentFile)
    commandLine("bash", "scripts/build_rust_backend.sh", "android")
    environment(
        "ANDROID_NDK_HOME",
        System.getenv("ANDROID_NDK_HOME")
            ?: android.sdkDirectory.resolve("ndk/30.0.16248370").absolutePath,
    )
    inputs.files(fileTree(rustBackendDir) {
        include("**/*.rs", "**/*.toml", "**/*.lock", "**/*.js", "**/*.tsv", "**/*.pem")
        exclude("target/**", "smoke/**")
    })
    inputs.property("abis", rustAndroidAbis)
    inputs.file(rootProject.file("../scripts/build_rust_backend.sh"))
    outputs.dir(rustBackendDir.resolve("target/bindings/kotlin"))
    outputs.dir(rustBackendDir.resolve("target/android/jniLibs"))
}
val buildDolbyDecoder = tasks.register<Exec>("buildDolbyDecoder") {
    val script = rootProject.file("../scripts/build_android_dolby.sh")
    val media3 = rootProject.extra["media3Version"].toString()
    val ndk = android.sdkDirectory.resolve("ndk/${android.ndkVersion}")
    commandLine(listOf("bash", script.absolutePath, dolbyDecoderDir.get().asFile.absolutePath,
        ndk.absolutePath, media3) + rustAndroidAbis)
    inputs.files(script, rootProject.file("../scripts/media3_ac4.patch"))
    inputs.property("media3", media3)
    inputs.property("abis", rustAndroidAbis)
    inputs.property("ndkVersion", android.ndkVersion.orEmpty())
    outputs.dirs(dolbyDecoderDir.map { it.dir("java") }, dolbyDecoderDir.map { it.dir("jni") })
}
tasks.named("preBuild").configure { dependsOn(buildRustBackend, buildDolbyDecoder) }

flutter {
    source = "../.."
}

dependencies {
    compileOnly("org.checkerframework:checker-qual:4.5.0")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    implementation("net.java.dev.jna:jna:5.19.1@aar")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation("com.google.android.gms:play-services-cast-framework:23.0.0")
    // The root build pins every Media3 module, video_player_android's too.
    implementation("androidx.media3:media3-exoplayer:${rootProject.extra["media3Version"]}")
    // NativeDownloadFinalizer imports FFmpegKit APIs directly. The Flutter
    // plugin owns the runtime AAR; compileOnly avoids packaging it twice here.
    compileOnly("com.antonkarpenko:ffmpeg-kit-audio:3.0.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213")
    // Keep Flutter integration_test's older runner aligned with native tests.
    debugImplementation("androidx.test:runner:1.7.0")
    debugImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.media:media:1.8.0")
}
