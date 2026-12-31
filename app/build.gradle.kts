plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "mt.marvin.dashcam"
    compileSdk = 36

    defaultConfig {
        applicationId = "mt.marvin.dashcam"
        minSdk = 31
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        targetSdk = 34
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
        // Comes from the MAPS_API_KEY repository secret at build time; never stored in the code.
        manifestPlaceholders["mapsKey"] = System.getenv("MAPS_API_KEY") ?: ""
    }

    // direct: from GitHub, updates itself. play: from Google Play, which does the updating and asks for a newer Android target.
    flavorDimensions += "store"
    productFlavors {
        create("direct") { dimension = "store" }
        create("play") { dimension = "store"; minSdk = 33; targetSdk = 36 }
    }

    signingConfigs {
        create("release") {
            // Same key as the Bedroom light app, encrypted with the KS_PASS repository secret.
            storeFile = file("../signing/release.p12")
            storeType = "pkcs12"
            storePassword = System.getenv("KS_PASS") ?: ""
            keyAlias = "light"
            keyPassword = System.getenv("KS_PASS") ?: ""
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
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    // Plays clips straight off the camera before you decide to save them.
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    // Live view from the camera (RTSP).
    implementation("androidx.media3:media3-exoplayer-rtsp:1.4.1")
    // Shrinks parking clips before they go to Drive.
    implementation("androidx.media3:media3-transformer:1.4.1")
    implementation("androidx.media3:media3-effect:1.4.1")
    // Lets the app's own update button hand over to Google Play.
    "playImplementation"("com.google.android.play:app-update:2.1.0")
    // Google map for Trips (only used when a Maps key was built in).
    implementation("com.google.android.gms:play-services-maps:19.0.0")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
