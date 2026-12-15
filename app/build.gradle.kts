plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.nexo.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.nexo.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                file("proguard-rules.pro")
            )
        }
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                file("proguard-rules.pro")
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

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1,LICENSE,NOTICE,LICENSE*,NOTICE*,INDEX.LIST,io.netty.versions.properties,DEPENDENCIES}"
        }
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.bundles.compose.ui)

    implementation(libs.androidx.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.appcompat)
    implementation(libs.material.icons.extended)

    implementation(libs.kotlin.stdlib)
    implementation(libs.kotlin.coroutines.core)
    implementation(libs.kotlin.coroutines.android)

    implementation(libs.okhttp)
    implementation(libs.okhttp.logging.interceptor)

    // Token storage (DataStore + EncryptedSharedPreferences)
    implementation(libs.datastore.preferences)
    implementation(libs.encryptedsharedpreferences)

    // --- Bedrock / NetherNet networking (versions verified in docs/DEPENDENCY_REFERENCE.md) ---
    implementation(libs.bedrock.connection) {
        exclude(group = "org.cloudburstmc.netty", module = "netty-transport-raknet")
    }
    implementation(libs.netty.raknet)
    implementation(libs.netty.nethernet) {
        exclude(group = "dev.kastle.webrtc", module = "webrtc-java")
    }
    implementation(libs.libdatachannel.android)
    implementation(libs.minecraft.auth)

    // Unit tests
    testImplementation(libs.junit)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.truth)
}
