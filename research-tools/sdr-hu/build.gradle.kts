plugins { alias(libs.plugins.android.application) }

val versionScript = providers.fileContents(rootProject.layout.projectDirectory.file("build-support/version_name.py")).asText.get()
val probeVersion = providers.exec {
    workingDir(rootDir)
    commandLine("python3", "-c", versionScript, rootDir.absolutePath)
}.standardOutput.asText.get().trim()

android {
    namespace = "fm.heterodyne.sdrhu"
    compileSdk = libs.versions.compile.sdk.get().toInt()
    buildToolsVersion = libs.versions.build.tools.get()
    defaultConfig {
        applicationId = "fm.heterodyne.probe.sdr6.hu"
        minSdk = libs.versions.min.sdk.get().toInt()
        targetSdk = libs.versions.compile.sdk.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = 1
        versionName = probeVersion
    }
    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(libs.versions.jdk.get())
        targetCompatibility = JavaVersion.toVersion(libs.versions.jdk.get())
    }
    buildFeatures { buildConfig = true }
    testOptions { unitTests.isIncludeAndroidResources = true }
}
kotlin { jvmToolchain(libs.versions.jdk.get().toInt()) }
dependencies {
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.bouncycastle)
}
