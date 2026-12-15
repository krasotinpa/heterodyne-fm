plugins { alias(libs.plugins.android.application) }

val versionScript = providers.fileContents(rootProject.layout.projectDirectory.file("build-support/version_name.py")).asText.get()
val probeVersion = providers.exec {
    workingDir(rootDir)
    commandLine("python3", "-c", versionScript, rootDir.absolutePath)
}.standardOutput.asText.get().trim()

android {
    useLibrary("android.car", false)
    namespace = "fm.heterodyne.motion"
    compileSdk = libs.versions.compile.sdk.get().toInt()
    buildToolsVersion = libs.versions.build.tools.get()
    defaultConfig {
        applicationId = "fm.heterodyne.probe.motion.hu"
        minSdk = libs.versions.min.sdk.get().toInt()
        targetSdk = libs.versions.compile.sdk.get().toInt()
        versionCode = 1
        versionName = probeVersion
    }
    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(libs.versions.jdk.get())
        targetCompatibility = JavaVersion.toVersion(libs.versions.jdk.get())
    }
    buildFeatures { buildConfig = true }
}
kotlin { jvmToolchain(libs.versions.jdk.get().toInt()) }
dependencies {
    testImplementation(libs.junit)
}
