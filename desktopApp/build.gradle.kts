import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.gradle.api.tasks.Exec

plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

dependencies {
    implementation(project(":shared"))

    implementation(libs.compose.ui)
    implementation(libs.kotlinx.coroutinesSwing)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.compose.uiToolingPreview)

    testImplementation(libs.kotlin.test)
}

val nativeBuildDirectory = rootProject.layout.projectDirectory.dir("native/build")
val nativeLibrary = nativeBuildDirectory.file("bin/radio_native.dll")

val configureNativeRadio = tasks.register<Exec>("configureNativeRadio") {
    workingDir(rootProject.projectDir)
    commandLine("cmake", "-S", "native", "-B", "native/build")
    inputs.file(rootProject.file("native/CMakeLists.txt"))
    inputs.dir(rootProject.file("native/src"))
    outputs.file(nativeBuildDirectory.file("CMakeCache.txt"))
}

val buildNativeRadio = tasks.register<Exec>("buildNativeRadio") {
    dependsOn(configureNativeRadio)
    workingDir(rootProject.projectDir)
    commandLine("cmake", "--build", "native/build", "--config", "Release")
    inputs.file(rootProject.file("native/CMakeLists.txt"))
    inputs.dir(rootProject.file("native/src"))
    outputs.file(nativeLibrary)
}

tasks.processResources {
    dependsOn(buildNativeRadio)
    from(nativeLibrary) {
        into("native")
    }
}

compose.desktop {
    application {
        mainClass = "org.example.radio.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "org.example.radio"
            packageVersion = "1.0.0"
        }
    }
}
