plugins { id("com.android.application") version "8.5.2" }
val reused = layout.buildDirectory.dir("generated/reused")
val syncPreviewSources by tasks.registering(Sync::class) {
    from(rootProject.file("../../app/src/main/java")) {
        include("com/cardesk/launcher/blind/parked/CameraTrialLease.java",
            "com/cardesk/launcher/blind/parked/ParkedCameraPreview.java")
    }
    into(reused)
}
android {
    namespace = "com.cardesk.parked.live"
    compileSdk = 30
    defaultConfig {
        applicationId = "com.cardesk.parked.live"
        minSdk = 26
        targetSdk = 29
        versionCode = 1
        versionName = "0.1-parked-live"
    }
    sourceSets.getByName("main").java.srcDir(reused)
    compileOptions { sourceCompatibility = JavaVersion.VERSION_1_8; targetCompatibility = JavaVersion.VERSION_1_8 }
}
tasks.named("preBuild") { dependsOn(syncPreviewSources) }
dependencies { testImplementation("junit:junit:4.13.2") }
