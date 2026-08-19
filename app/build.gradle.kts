plugins {
    id("com.android.application")
    id("com.google.devtools.ksp") version "2.3.10"
}

android {

    namespace =
        "com.devzyden.pedodevandroid"

    compileSdk =
        36

    buildFeatures {
        viewBinding =
            true
    }

    defaultConfig {

        applicationId =
            "com.devzyden.pedodevandroid"

        minSdk =
            24

        targetSdk =
            36

        versionCode =
            1

        versionName =
            "1.0"

        testInstrumentationRunner =
            "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {

        release {

            isMinifyEnabled =
                false

            proguardFiles(
                getDefaultProguardFile(
                    "proguard-android-optimize.txt",
                ),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {

        isCoreLibraryDesugaringEnabled = true

        sourceCompatibility =
            JavaVersion.VERSION_11

        targetCompatibility =
            JavaVersion.VERSION_11
    }
}

dependencies {

    coreLibraryDesugaring(
        "com.android.tools:desugar_jdk_libs:2.0.3",
    )

    implementation(
        libs.androidx.core.ktx,
    )

    implementation(
        libs.androidx.appcompat,
    )

    implementation(
        libs.material,
    )

    implementation(
        libs.androidx.activity,
    )

    implementation(
        libs.androidx.constraintlayout,
    )

    // Lifecycle
    implementation(
        "androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.2",
    )

    implementation(
        "androidx.lifecycle:lifecycle-runtime-ktx:2.9.2",
    )

    /*
     * Activity Recognition:
     * - Transition API
     * - Sampling API
     */
    implementation(
        "com.google.android.gms:play-services-location:21.3.0",
    )

    /*
     * Keep for now if any existing recording code still imports
     * Google Fitness APIs.
     *
     * After this vehicle test:
     * Find in Files -> "com.google.android.gms.fitness"
     * and remove this dependency if there are zero usages.
     */
    implementation(
        "com.google.android.gms:play-services-fitness:21.3.0",
    )

    // DataStore
    implementation(
        "androidx.datastore:datastore-preferences:1.1.7",
    )

    // WorkManager
    implementation(
        "androidx.work:work-runtime-ktx:2.10.2",
    )

    // Room
    val roomVersion =
        "2.8.4"

    implementation(
        "androidx.room:room-runtime:$roomVersion",
    )

    implementation(
        "androidx.room:room-ktx:$roomVersion",
    )

    ksp(
        "androidx.room:room-compiler:$roomVersion",
    )

    testImplementation(
        libs.junit,
    )

    androidTestImplementation(
        libs.androidx.junit,
    )

    androidTestImplementation(
        libs.androidx.espresso.core,
    )
}