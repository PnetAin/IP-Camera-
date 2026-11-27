plugins {
    id("com.android.application") // AGP 9 compiles Kotlin natively; no separate Kotlin plugin
}

android {
    namespace = "com.ipcamera"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.ipcamera"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }
    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        resources.excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/DEPENDENCIES")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.1")
    implementation("androidx.lifecycle:lifecycle-service:2.8.4")

    val camerax = "1.3.4"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")

    implementation("org.nanohttpd:nanohttpd:2.3.1")                 // embedded HTTP server
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")        // self-signed cert generation
    implementation("androidx.security:security-crypto:1.1.0-alpha06") // Keystore-backed encrypted prefs
}
