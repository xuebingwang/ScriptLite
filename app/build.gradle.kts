plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.scriptlite.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.scriptlite.app"
        minSdk = 30
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0-spike"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

}

dependencies {
    implementation(project(":core-a11y"))
    implementation(project(":core-image"))
    implementation(project(":core-script"))
    implementation(project(":feature-editor"))
    // 阶段 B：core-script 的 QuickJsScriptEngine 为 suspend API，:app 主线程协程需要 Main dispatcher。
    implementation(libs.coroutines.android)
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
