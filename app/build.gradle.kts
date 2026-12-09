plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}
android {
    namespace = "com.secrm"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.secrm"
        minSdk = 30 // auth-bound Keystore key (setUserAuthenticationParameters)
        targetSdk = 34
        // A CI build is numbered by its workflow run and named with its commit, so the build on a phone can be
        // told apart: 1.0.<run>-<short sha>. A local build has neither and is 1.0.0-dev.
        val run = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
        val sha = System.getenv("GITHUB_SHA")?.take(7).orEmpty()
        versionCode = run ?: 1
        versionName = if (run == null) "1.0.0-dev" else "1.0.$run" + if (sha.isEmpty()) "" else "-$sha"
        ndk {
            abiFilters += "arm64-v8a" // phones only; no 32-bit builds
            // CI's emulator tests (-Psecrm.emulator=true) run on x86_64; the phone APK stays arm64 only.
            if (providers.gradleProperty("secrm.emulator").orNull == "true") abiFilters += "x86_64"
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    // CI signs with one fixed key (from repo secrets) so builds update in place.
    System.getenv("SIGNING_PASSWORD")?.let { pw ->
        val ci = signingConfigs.create("ci") {
            storeFile = rootProject.file("signing.jks")
            storePassword = pw; keyAlias = "secrm"; keyPassword = pw
        }
        buildTypes.getByName("debug").signingConfig = ci
        buildTypes.getByName("release").signingConfig = ci
    }
    packaging {
        // Compress native libraries in the APK (the Go networking library is large).
        jniLibs.useLegacyPackaging = true
        dex.useLegacyPackaging = true
        resources.excludes += setOf(
            "META-INF/versions/**/OSGI-INF/MANIFEST.MF",
            "META-INF/versions/**/OSGI-INF/",
            "META-INF/INDEX.LIST",
            "META-INF/DEPENDENCIES",
            "META-INF/io.netty.versions.properties",
            "META-INF/*.kotlin_module",
            "META-INF/AL2.0",
            "META-INF/LGPL2.1"
        )
    }
}
dependencies {
    val bom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.navigation:navigation-compose:2.9.8")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")

    implementation(project(":core:design"))
    implementation(project(":core:security"))
    implementation(project(":core:tunnel"))
    implementation(project(":core:ssh"))
    implementation(project(":core:ssh-tools"))
    implementation(project(":core:terminal"))
    implementation(project(":core:domain"))
    implementation(project(":core:server-mcp"))
    implementation(project(":core:server-http"))
    implementation(project(":core:mcp"))

    testImplementation("junit:junit:4.13.2")

    // Emulator UI and flow tests (app/src/androidTest); CI runs them against test SSH hosts on the runner.
    androidTestImplementation(bom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
