plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.scriptlite.spike.template"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.scriptlite.spike.template"
        minSdk = 30
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }


    androidResources {
        // PNG 素材已是压缩格式，避免 aapt 再次处理；仍需保持原始字节以便精确裁剪。
        noCompress += "png"
    }

    buildTypes {
        release {
            // 仅用于真机性能验证：非 debuggable，但用 debug keystore 签名以便直接安装。
            isDebuggable = false
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}

dependencies {
    // 仅依赖纯 JVM 可复用基准逻辑，不把 Spike 算法放进产品模块。
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
