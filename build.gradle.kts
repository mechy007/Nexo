buildscript {
    // Plugin versions come from the version catalog via `libs`.
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
}

tasks.register("clean") {
    delete(rootProject.buildDir)
}
