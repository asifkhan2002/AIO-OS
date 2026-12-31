plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val generatedSourceAssetsDir = layout.buildDirectory.dir("generated/sourceZipAssets")

val generateSourceZip by tasks.registering(Zip::class) {
    archiveFileName.set("AIO_OS_src.zip")
    destinationDirectory.set(generatedSourceAssetsDir)

    from(rootProject.layout.projectDirectory) {
        include(
            "app/src/**",
            "scripts/**",
            "build.gradle.kts",
            "settings.gradle.kts",
            "gradle.properties",
            "README.md",
            "LICENSE",
            "app/build.gradle.kts",
            "app/proguard-rules.pro"
        )
        exclude(
            "**/jniLibs/**/*.so",
            "**/assets/**/*.fd",
            "**/assets/AIO_OS_src.zip",
            "**/*.keystore",
            "**/*.jks",
            "**/local.properties",
            "**/.git/**",
            "**/build/**",
            "**/.qemu-build/**"
        )
    }
}

android {
    namespace = "com.aioos.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.aioos.app"
        minSdk = 29
        targetSdk = 35
        val runNum = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionCode = runNum
        versionName = "1.0.$runNum"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        create("release") {
            val ksPath = System.getenv("AIO_OS_KEYSTORE_PATH")
                ?: project.findProperty("AIO_OS_KEYSTORE_PATH")?.toString()
            if (!ksPath.isNullOrBlank() && file(ksPath).exists()) {
                storeFile = file(ksPath)
                storePassword = System.getenv("AIO_OS_KEYSTORE_PASSWORD")
                    ?: project.findProperty("AIO_OS_KEYSTORE_PASSWORD")?.toString() ?: ""
                keyAlias = System.getenv("AIO_OS_KEY_ALIAS")
                    ?: project.findProperty("AIO_OS_KEY_ALIAS")?.toString() ?: "aioos"
                keyPassword = System.getenv("AIO_OS_KEY_PASSWORD")
                    ?: project.findProperty("AIO_OS_KEY_PASSWORD")?.toString() ?: ""
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val relSigning = signingConfigs.findByName("release")
            if (relSigning?.storeFile != null) {
                signingConfig = relSigning
            }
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

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    sourceSets {
        getByName("main") {
            assets.srcDir(generatedSourceAssetsDir)
        }
    }

    packaging {
        jniLibs {
            // Required on Android 10+ so QEMU binaries packaged as lib*.so
            // are extracted to nativeLibraryDir with execute permissions.
            useLegacyPackaging = true
        }
    }
}

tasks.named("preBuild") {
    dependsOn(generateSourceZip)
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
