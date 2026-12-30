plugins {
    id("com.android.application") version "9.1.1" apply false
    id("com.android.library") version "9.1.1" apply false
    id("org.jetbrains.kotlin.android") version "2.2.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20" apply false
}

// Two audited Apache-2.0 variants. Do not substitute Gradle's own plugin classpath.
subprojects {
    configurations.configureEach {
        resolutionStrategy.dependencySubstitution {
            substitute(module("androidx.activity:activity"))
                .using(module("dev.hoshino.platform:activity:1.10.1-hoshino.1"))
                .because("Use Android system photo pickers or the standard document fallback")
            substitute(module("com.squareup.okhttp3:okhttp"))
                .using(module("dev.hoshino.platform:okhttp:4.12.0-hoshino.1"))
                .because("Use the Android platform TLS adapter without optional Play integration")
        }
    }
}
