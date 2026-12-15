plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.example.linuxterm"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.example.linuxterm"
        minSdk = 26
        targetSdk = 28   // lets the app exec binaries; sideload only (not Play Store)
        versionCode = 1
        versionName = "1.0"
    }
    packaging { jniLibs { useLegacyPackaging = true } } // extracts libproot.so to disk
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("org.apache.commons:commons-compress:1.26.2")
    implementation("org.tukaani:xz:1.9")
}

val fetchLibs = tasks.register<Exec>("fetchLibs") {
    commandLine("bash", "${rootDir}/fetch-libs.sh")
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(fetchLibs) }

val fetchSquash = tasks.register<Exec>("fetchSquash") {
    commandLine("bash", "${rootDir}/fetch-squash.sh")
    isIgnoreExitValue = true   // never break the app build if this optional piece fails
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(fetchSquash) }
