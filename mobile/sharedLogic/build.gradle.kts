import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.androidLibrary)
    alias(libs.plugins.kotlinSerialization)
}

android {
    namespace = "com.amwolfstein.sistrum.sharedLogic"
    compileSdk {
        version = release(libs.versions.android.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.android.compileSdkMinor.get().toInt()
        }
    }
    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_21
    }
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.kotlin.testJunit)
    testImplementation(libs.kotlinx.coroutines.test)
}

// Locked workflow checks invoke the former KMP host-test task name and read its
// JUnit XML from test-results/testAndroidHostTest.
afterEvaluate {
    tasks.named<Test>("testDebugUnitTest") {
        reports.junitXml.outputLocation.set(layout.buildDirectory.dir("test-results/testAndroidHostTest"))
        reports.html.outputLocation.set(layout.buildDirectory.dir("reports/tests/testAndroidHostTest"))
    }
}

tasks.register("testAndroidHostTest") {
    group = "verification"
    description = "Runs the sharedLogic Android host unit tests."
    dependsOn("testDebugUnitTest")
}
