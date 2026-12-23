plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.scriptlite.spike.t25"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.scriptlite.spike.t25"
        minSdk = 30
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // 仅用于 T25 真机验收：依赖 core-image（ImageMatcher/TemplateMatcher/ColorMatcher/PixelBuffer）与
    // core-a11y（T21 缓存帧联动），不依赖产品 app，不引入其他库。
    implementation(project(":core-image"))
    implementation(project(":core-a11y"))
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
