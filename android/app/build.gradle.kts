plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// Set by the GitHub workflow (android.yml); local builds are "0.0.0-dev".
val appVersionName: String = System.getenv("WHEREEQ_VERSION_NAME") ?: "0.0.0-dev"
val appVersionCode: Int = System.getenv("WHEREEQ_VERSION_CODE")?.toIntOrNull() ?: 1

android {
    namespace = "com.adamselite.whereeq"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.adamselite.whereeq"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
    }

    // Optional fixed signing key (GitHub secrets), so a new build installs over the old one.
    signingConfigs {
        create("fixed") {
            val ks = System.getenv("WHEREEQ_KEYSTORE_FILE")
            if (ks != null) {
                storeFile = file(ks)
                storePassword = System.getenv("WHEREEQ_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("WHEREEQ_KEY_ALIAS")
                keyPassword = System.getenv("WHEREEQ_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            if (System.getenv("WHEREEQ_KEYSTORE_FILE") != null) signingConfig = signingConfigs.getByName("fixed")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
