plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.irremote.tv"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.irremote.tv"
        minSdk = 21
        targetSdk = 35
        versionCode = 13
        versionName = "1.12"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.isIncludeAndroidResources = true
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":common"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
}

// Conscrypt, the TLS library of Android that Robolectric brings along, needs this to act as the test's fake TV.
tasks.withType<Test>().configureEach { jvmArgs("--add-opens=java.base/java.net=ALL-UNNAMED") }
