import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Read the helper as a tracked input too: edits must invalidate configuration cache.
val versionScript = providers.fileContents(
    rootProject.layout.projectDirectory.file("build-support/version_name.py")
).asText.get()
val versionOutput = providers.exec {
    workingDir(rootDir)
    commandLine("python3", "-c", versionScript, rootDir.absolutePath)
}
// providers.exec rechecks output before reusing configuration cache.
val appVersionName = versionOutput.standardOutput.asText.get().trim()
val versionWarning = versionOutput.standardError.asText.get().trim()
if (versionWarning.isNotEmpty()) logger.warn(versionWarning)

// Verify the pinned release even when assembling an APK without running unit tests.
val bundledCatalog = layout.projectDirectory.file("src/main/assets/catalogs/catalog-full-2026-11-29.zip")
val verifyBundledCatalog by tasks.registering {
    inputs.file(bundledCatalog)
    doLast {
        val actual = MessageDigest.getInstance("SHA-256").digest(inputs.files.singleFile.readBytes()).toHexString()
        check(actual == "816fa1d3fea4fa8e24f822b73de621ba30208a06154e917bb701e67bba204053") {
            "Bundled ZIP differs from catalog release v2026-11-29: $actual"
        }
    }
}
tasks.named("preBuild").configure { dependsOn(verifyBundledCatalog) }

val testedVariant = providers.gradleProperty("heterodyne.testBuildType").getOrElse("debug").also {
    require(it in listOf("debug", "preflight", "fmQuality", "sdrDiagnostics", "bluetoothDiagnostics"))
}

android {
    namespace = "fm.heterodyne.app"
    compileSdk = libs.versions.compile.sdk.get().toInt()
    buildToolsVersion = libs.versions.build.tools.get()
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        applicationId = "fm.heterodyne.app"
        minSdk = libs.versions.min.sdk.get().toInt()
        targetSdk = libs.versions.target.sdk.get().toInt()
        versionCode = 1
        versionName = appVersionName
        val freeEdition = providers.gradleProperty("heterodyne.edition").orNull == "FREE"
        buildConfigField("boolean", "FREE_EDITION", freeEdition.toString())
        buildConfigField("boolean", "SDR_AUDIO_DIAGNOSTICS", "false")
        buildConfigField("boolean", "STAMP_PLAYBACK_EVENTS", "false")
        testInstrumentationRunner = when (testedVariant) {
            "fmQuality" -> "fm.heterodyne.app.qualitywizard.WizardEmulatorRunner"
            "sdrDiagnostics" -> "fm.heterodyne.app.test.SdrDiagnosticsEmulatorRunner"
            else -> "fm.heterodyne.app.test.EmulatorOnlyRunner"
        }
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        debug {
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        }
        create("gpsCheck") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".gpscheck"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "debug"
        }
        create("fmQuality") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".fmquality"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "debug"
        }
        create("bluetoothDiagnostics") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".btdiagnostics"
            buildConfigField("boolean", "STAMP_PLAYBACK_EVENTS", "true")
            versionNameSuffix = "-bt420"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "debug"
        }
        create("sdrDiagnostics") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".sdrdiagnostics"
            buildConfigField("boolean", "SDR_AUDIO_DIAGNOSTICS", "true")
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "debug"
        }
        create("preflight") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".preflight"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "debug"
        }
    }

    testBuildType = testedVariant

    externalNativeBuild {
        ndkBuild { path = file("src/main/jni/Android.mk") }
    }

    for (variant in listOf("gpsCheck", "preflight")) {
        sourceSets.getByName(variant).kotlin.srcDir("src/synthetic/kotlin")
    }
    sourceSets.maybeCreate("testBluetoothDiagnostics").kotlin.srcDir("src/synthetic/kotlin")

    // The recorded RDS subcarrier is packaged only in the preflight instrumentation APK.
    sourceSets.maybeCreate("androidTestPreflight").apply {
        assets.srcDir("src/test/resources/rds")
        kotlin.srcDir(projectDir.resolve("../build-support/android-test-evidence/kotlin"))
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions { unitTests.isIncludeAndroidResources = true }

    lint {
        // ADR 0002 deliberately targets API 30 for sideloading on the head unit.
        // This check enforces Google Play publication policy.
        disable += "ExpiredTargetSdkVersion"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(libs.versions.jdk.get())
        targetCompatibility = JavaVersion.toVersion(libs.versions.jdk.get())
    }
}

kotlin {
    jvmToolchain(libs.versions.jdk.get().toInt())
}

// AGP 9 otherwise creates unit tests only for testBuildType (normally debug).
for (variant in listOf("preflight", "fmQuality", "bluetoothDiagnostics")) {
    androidComponents.beforeVariants(androidComponents.selector().withBuildType(variant)) {
        it.hostTests[com.android.build.api.variant.HostTestBuilder.UNIT_TEST_TYPE]?.enable = true
    }
}

dependencies {
    implementation(project(":ui-contract"))
    implementation(project(":ui-compose"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.activity.compose)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.bouncycastle)
    debugImplementation(libs.compose.ui.test.manifest)
    "preflightImplementation"(libs.compose.ui.test.manifest)
    "fmQualityImplementation"(libs.compose.ui.test.manifest)
    "bluetoothDiagnosticsImplementation"(libs.compose.ui.test.manifest)
    "sdrDiagnosticsImplementation"(libs.compose.ui.test.manifest)
    testImplementation(libs.junit)
    testImplementation(testFixtures(project(":ui-contract")))
    testImplementation(libs.json)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}
