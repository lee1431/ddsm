plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.llsshh.ddsm"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.llsshh.ddsm"
        minSdk = 26
        targetSdk = 34
        versionCode = 5
        versionName = "1.4.0"
        manifestPlaceholders["naverMapKeyId"] = providers.gradleProperty("NAVER_MAP_KEY_ID").orElse("wwowrt4n6u").get()
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("com.naver.maps:map-sdk:3.22.1")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.webkit:webkit:1.11.0")
    implementation("com.google.android.gms:play-services-location:21.3.0")
}

