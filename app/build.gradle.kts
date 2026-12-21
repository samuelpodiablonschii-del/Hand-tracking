import java.net.URL
plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

val modelFile = layout.projectDirectory.file("src/main/assets/hand_landmarker.task")
val fetchModel by tasks.registering {
    outputs.file(modelFile)
    doLast {
        val target = modelFile.asFile
        if (!target.exists() || target.length() < 1_000_000L) {
            target.parentFile.mkdirs()
            URL("https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task")
                .openStream().use { input -> target.outputStream().use { output -> input.copyTo(output) } }
        }
        check(target.length() > 1_000_000L) { "Hand model download is incomplete" }
    }
}
android {
    namespace = "com.trg.handtracking"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.trg.handtracking"
        minSdk = 28
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
        externalNativeBuild { cmake { cppFlags += "-std=c++17" } }
    }
    buildTypes { release { isMinifyEnabled = false } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
}
tasks.named("preBuild").configure { dependsOn(fetchModel) }
dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.10.0")
    implementation("androidx.camera:camera-core:1.4.2")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    implementation("com.google.mediapipe:tasks-vision:0.10.21")
}
