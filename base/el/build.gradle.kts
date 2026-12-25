// EL: autonomous DJ / radio system inside Ensemble C⁰.
// Pure Kotlin, no Android: the recommendation logic, session state and queue policy run
// locally on the phone and are unit-testable on the JVM. The app layer adapts C⁰ library,
// playback and metadata into this module; this module never depends on C⁰'s recommendation
// engines (YouRadio, Zeek, AutoMix planner).
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
