plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 内置 API Key 走环境变量注入（CI 里来自 GitHub Actions Secret），源码里不出现明文
val nvapiKey: String = (System.getenv("NVAPI_KEY") ?: "").trim().replace("\"", "")

android {
    namespace = "com.doubao.ocstudio"
    compileSdk = 34

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        applicationId = "com.doubao.ocstudio"
        minSdk = 24
        targetSdk = 34
        versionCode = 3
        versionName = "0.3"
        buildConfigField("String", "NVAPI_KEY", "\"$nvapiKey\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    packaging {
        resources.excludes += setOf("META-INF/*.kotlin_module")
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
