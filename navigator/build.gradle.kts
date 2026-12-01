import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val sharedQr by tasks.registering(Sync::class) {
    from(rootProject.file("app/src/main/java/com/safestitch/app/qr/QrCodec.kt"))
    into(layout.buildDirectory.dir("generated/shared-qr"))
}

android {
    namespace = "com.safestitch.navigator"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.safestitch.navigator"
        minSdk = 28
        targetSdk = 36
        versionCode = 2
        versionName = "0.2"
    }
    buildFeatures { compose = true; buildConfig = true }
    sourceSets.getByName("main").kotlin.srcDir(layout.buildDirectory.dir("generated/shared-qr").get().asFile)
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
tasks.named("preBuild") { dependsOn(sharedQr) }

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.zxing.core)
    testImplementation(libs.junit)
}
