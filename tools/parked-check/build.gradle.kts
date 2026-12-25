plugins {
    id("com.android.application") version "8.5.2"
    id("org.jetbrains.kotlin.android") version "1.9.24"
}
val reused = layout.buildDirectory.dir("generated/reused")
val syncPreviewSources by tasks.registering(Sync::class) {
    from(rootProject.file("../../app/src/main/java")) {
        include("com/cardesk/launcher/blind/BlindPreviewSettings.kt", "com/cardesk/launcher/blind/BlindSpotPolicy.kt", "com/cardesk/launcher/blind/BlindSourcePlan.kt", "com/cardesk/launcher/core/diagnostics/BlindFirmwareReader.kt")
    }
    into(reused)
}
android {
    namespace = "com.cardesk.parked"
    compileSdk = 30
    defaultConfig {
        applicationId = "com.cardesk.parked.r2"
        minSdk = 26
        targetSdk = 29
        versionCode = 2
        versionName = "0.2-parked-readonly"
    }
    sourceSets.getByName("main").java.srcDir(reused)
    compileOptions { sourceCompatibility = JavaVersion.VERSION_1_8; targetCompatibility = JavaVersion.VERSION_1_8 }
    kotlinOptions { jvmTarget = "1.8" }
}
tasks.named("preBuild") { dependsOn(syncPreviewSources) }
