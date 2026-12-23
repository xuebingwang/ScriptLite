pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "ScriptLite"

include(":app")
include(":core-a11y")
include(":core-image")
include(":core-script")
include(":feature-editor")

// Verification-only demo apps. They are not dependencies of :app.
include(":spikes:quickjs-demo")
include(":spikes:template-demo")

// Integration gate: accessibility + image matching + script engine end-to-end.
include(":spikes:e2e-demo")

// T10 accessibility service acceptance demo (verification-only, not a dependency of :app).
include(":spikes:t10-demo")

// T20 screenshot provider acceptance demo (verification-only, not a dependency of :app).
include(":spikes:t20-demo")

// T21 screenshot cache & frequency acceptance demo (verification-only, not a dependency of :app).
include(":spikes:t21-demo")

// T22 pixel buffer & image conversion acceptance demo (verification-only, not a dependency of :app).
include(":spikes:t22-demo")

// T23 findColor region/threshold acceptance demo (verification-only, not a dependency of :app).
include(":spikes:t23-demo")

// T25 findImage product integration acceptance demo (verification-only, not a dependency of :app).
include(":spikes:t25-demo")

// Spike A (T11 state/guide + T14 disconnect/reconnect recovery) acceptance demo (verification-only).
include(":spikes:t11-demo")

// Spike B (T12 node tree + T13 gesture) acceptance demo (verification-only).
include(":spikes:t12-demo")

// Spike C (core-script minimal script execution in app call chain) demo (verification-only).
include(":spikes:script-demo")
