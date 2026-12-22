plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.scriptlite.spike.quickjs"
    compileSdk = 35

    defaultConfig {
        minSdk = 30
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    buildFeatures {
        buildConfig = true
    }

    flavorDimensions += "engine"
    productFlavors {
        // 正常验证包：包含 quickjs-kt。
        create("withQjs") {
            dimension = "engine"
            applicationIdSuffix = ".withqjs"
            versionNameSuffix = "-withqjs"
        }
        // 空壳对照包：用于测量引入 quickjs-kt 前后的 APK 体积差。
        create("baseline") {
            dimension = "engine"
            applicationIdSuffix = ".baseline"
            versionNameSuffix = "-baseline"
        }
    }

    buildTypes {
        release {
            // 体积对比与真机运行都用非 debuggable 的 release 包，签名使用 debug keystore。
            isDebuggable = false
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

}

dependencies {
    add("withQjsImplementation", "io.github.dokar3:quickjs-kt:${libs.versions.quickjs.get()}")
    implementation(libs.coroutines.android)
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
