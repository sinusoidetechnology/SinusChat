import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.ksp)
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun fcmProp(key: String) = (localProps.getProperty(key) ?: "").trim().replace("\"", "")

val appLocales: List<String> = listOf("pl") + (file("src/main/res").listFiles() ?: emptyArray())
    .filter { it.isDirectory && it.name.matches(Regex("values-[a-z]{2}(-r[A-Z]{2})?")) && File(it, "strings.xml").exists() }
    .map { it.name.removePrefix("values-") }
    .sorted()

android {
    namespace = "pl.sinusoide.sinuschat"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "pl.sinusoide.sinuschat"
        minSdk = 26
        targetSdk = 36
        versionCode = 32
        versionName = "1.6.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        val testServer = project.hasProperty("testserver")
        buildConfigField("String", "API_HOST", if (testServer) "\"test.sinusoide.pl\"" else "\"api.sinusoide.pl\"")
        if (testServer) {
            applicationIdSuffix = ".srvtest"
            versionNameSuffix = "-test"
        }
        manifestPlaceholders["appLabel"] = if (testServer) "SinusChat TEST" else "@string/app_name"
        buildConfigField("String", "FCM_API_KEY", "\"${fcmProp("fcm.apiKey")}\"")
        buildConfigField("String", "FCM_APP_ID", "\"${fcmProp("fcm.appId")}\"")
        buildConfigField("String", "FCM_PROJECT_ID", "\"${fcmProp("fcm.projectId")}\"")
        buildConfigField("String", "FCM_SENDER_ID", "\"${fcmProp("fcm.senderId")}\"")

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    val keystorePath = System.getenv("KEYSTORE_PATH") ?: (project.findProperty("KEYSTORE_PATH") as? String)
    signingConfigs {
        if (!keystorePath.isNullOrBlank() && file(keystorePath).exists()) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD") ?: (project.findProperty("KEYSTORE_PASSWORD") as? String)
                keyAlias = System.getenv("KEY_ALIAS") ?: (project.findProperty("KEY_ALIAS") as? String)
                keyPassword = System.getenv("KEY_PASSWORD") ?: (project.findProperty("KEY_PASSWORD") as? String)
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (project.hasProperty("r8test")) {
                signingConfig = signingConfigs.getByName("debug")
            } else if (signingConfigs.findByName("release") != null) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            ndk {
                debugSymbolLevel = "SYMBOL_TABLE"
            }
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
        isCoreLibraryDesugaringEnabled = true
    }

    androidResources {
        noCompress += listOf("task", "tflite", "litertlm")
        localeFilters += appLocales
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/LICENSE", "META-INF/NOTICE",
                "*.dylib", "**/*.dylib", "*.dll", "**/*.dll",
                "org/bouncycastle/pqc/crypto/picnic/**"
            )
        }
        jniLibs {
            useLegacyPackaging = true
            excludes += setOf("**/libsignal_jni_testing.so")
            pickFirsts += setOf("lib/arm64-v8a/libc++_shared.so")
        }
    }
}

kotlin {
    jvmToolchain(21)
}

configurations.configureEach {
    resolutionStrategy {
        force("com.google.crypto.tink:tink-android:1.24.0")
        dependencySubstitution {
            substitute(module("com.google.crypto.tink:tink")).using(module("com.google.crypto.tink:tink-android:1.24.0"))
        }
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.constraintlayout)
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("androidx.fragment:fragment-ktx:1.8.3")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.window:window:1.4.0")
    implementation("androidx.coordinatorlayout:coordinatorlayout:1.2.0")
    implementation("androidx.exifinterface:exifinterface:1.4.2")

    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("com.google.zxing:core:3.5.3")

    implementation("com.duckduckgo.translatekit:translate-kit-android:0.1.0")

    implementation("com.google.ai.edge.litertlm:litertlm-android:0.11.0")

    implementation("androidx.biometric:biometric:1.1.0")

    implementation("com.google.firebase:firebase-messaging:26.0.3")

    implementation("org.signal:libsignal-android:0.110.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    implementation("org.conscrypt:conscrypt-android:2.10.0")

    implementation("pl.sinusoide.sinuschat:link:1.0")

    implementation("io.github.webrtc-sdk:android:150.7871.10")

    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("com.google.crypto.tink:tink-android:1.24.0")
    implementation("org.unifiedpush.android:connector:3.3.6")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("com.google.android.gms:play-services-auth:21.2.0")

    implementation("com.googlecode.libphonenumber:libphonenumber:9.0.46")

    implementation("com.github.bumptech.glide:glide:4.16.0")

    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    implementation("net.zetetic:sqlcipher-android:4.22.0")
    implementation("androidx.sqlite:sqlite:2.4.0")

    implementation("androidx.lifecycle:lifecycle-livedata-ktx:2.7.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.7.0")
    implementation("androidx.lifecycle:lifecycle-process:2.7.0")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-sse:4.12.0")

    implementation("info.guardianproject:tor-android:0.4.9.18.1")

    implementation("androidx.work:work-runtime-ktx:2.9.0")
    implementation("androidx.media3:media3-transformer:1.11.1")
    implementation("androidx.media3:media3-effect:1.11.1")
    implementation("androidx.media3:media3-common:1.11.1")

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}
