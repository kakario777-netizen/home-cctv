plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val vName = (project.findProperty("versionName") as String?) ?: "0.1.0"
val vCode = vName.split(".").map { it.toIntOrNull() ?: 0 }.let {
    it.getOrElse(0) { 0 } * 10000 + it.getOrElse(1) { 0 } * 100 + it.getOrElse(2) { 0 }
}

android {
    namespace = "com.kakario.homecctv"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.kakario.homecctv"
        minSdk = 19
        multiDexEnabled = true
        targetSdk = 34
        versionCode = vCode
        versionName = vName
    }

    signingConfigs {
        create("release") {
            val ks = System.getenv("KEYSTORE_PATH")
            if (ks != null) {
                storeFile = file(ks)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = "homecctv"
                keyPassword = System.getenv("KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.multidex:multidex:2.0.1")
    // 안드로이드 4.4 지원용 WebRTC (영상은 P2P만, 중계 없음)
    implementation("org.webrtc:google-webrtc:1.0.32006")
    // 오래된 폰에서도 최신 보안 연결(TLS 1.2+)이 되도록
    implementation("org.conscrypt:conscrypt-android:2.5.2")
}
