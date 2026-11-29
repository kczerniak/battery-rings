plugins {
    id("com.android.application")
}

android {
    namespace = "cloud.kanvos.battwidget"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        // Musi być identyczne z apką na telefonie, inaczej Data Layer nie połączy obu stron
        applicationId = "cloud.kanvos.battwidget"
        minSdk = 30
        targetSdk = 37
        versionCode = 7
        versionName = "0.4.0"
    }

    // Ten sam klucz co apka na telefonie (patrz app/build.gradle.kts)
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
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            if (keystore != null) signingConfig = signingConfigs.getByName("release")
        }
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
    implementation("com.google.android.gms:play-services-wearable:20.0.1")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.11.0")
}
