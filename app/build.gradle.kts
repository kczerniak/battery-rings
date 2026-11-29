plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "cloud.kanvos.battwidget"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "cloud.kanvos.battwidget"
        minSdk = 33
        targetSdk = 37
        versionCode = 7
        versionName = "0.4.0"
    }

    // Klucz release trzymany poza repo: ścieżka i hasło w ~/.gradle/gradle.properties.
    // Telefon i zegarek muszą być podpisane tym samym kluczem (wymóg Data Layer).
    val keystore = providers.gradleProperty("BATTWIDGET_KEYSTORE").orNull
    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = file(keystore)
            storePassword = providers.gradleProperty("BATTWIDGET_KEYSTORE_PASSWORD").get()
            keyAlias = "battwidget"
            keyPassword = storePassword
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keystore != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        compose = true
    }

    // Tylko języki, na które apka jest przetłumaczona (biblioteki wnoszą ~80 innych)
    androidResources {
        localeFilters += setOf("en", "pl")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.glance:glance-appwidget:1.2.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("com.google.android.gms:play-services-wearable:20.0.1")
    // play-services ciągnie Fragment 1.1.0, który psuje Activity Result API; podbijamy
    implementation("androidx.fragment:fragment:1.9.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.11.0")
    testImplementation("junit:junit:4.13.2")
}
