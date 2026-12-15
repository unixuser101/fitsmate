import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")
    implementation("org.json:json:20240303")
    implementation("org.slf4j:slf4j-nop:2.0.16")
}

// The build number, for the update check.
val genDir = layout.buildDirectory.dir("generated/buildinfo")
val buildInfo by tasks.registering {
    outputs.dir(genDir)
    doLast {
        val f = genDir.get().file("app/fitsmate/desktop/BuildInfo.kt").asFile
        f.parentFile.mkdirs()
        f.writeText("package app.fitsmate.desktop\n\nobject BuildInfo {\n    const val BUILD = $build\n    const val REPO = \"unixuser101/fitsmate\"\n}\n")
    }
}
sourceSets.main { kotlin.srcDir(genDir) }
tasks.named("compileKotlin") { dependsOn(buildInfo) }

compose.desktop {
    application {
        mainClass = "app.fitsmate.desktop.MainKt"
        // Up to half the PC's memory while stacking, and give it back to Windows when idle: a
        // periodic collection every 30 s shrinks the heap to what is really in use.
        jvmArgs += listOf(
            "-XX:MaxRAMPercentage=50", "-XX:+UseG1GC", "-XX:G1PeriodicGCInterval=30000",
            "-XX:MinHeapFreeRatio=10", "-XX:MaxHeapFreeRatio=30",
        )
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Dmg, TargetFormat.Deb)
            packageName = "FitsMate"
            packageVersion = "1.0.$build"
            description = "Copy, review and stack smart telescope images"
            vendor = "FitsMate"
            modules(
                "java.naming", "java.management", "java.logging", "java.security.jgss", "java.sql", "java.net.http",
                "java.prefs", "jdk.httpserver", "jdk.management", "jdk.crypto.ec", "jdk.unsupported", "jdk.charsets", "jdk.localedata", "jdk.zipfs",
            )
            // Explorer's "Open with" and double-click for FITS files open them straight in the viewer.
            for (ext in listOf("fits", "fit", "fts")) fileAssociation("image/fits", ext, "FITS image")
            windows {
                iconFile.set(project.file("icon.ico"))
                menuGroup = "FitsMate"
                shortcut = true
                upgradeUuid = "6f0d1f5e-3c55-4d51-9a43-6b5d0c4f8e21"
            }
        }
    }
}

// Opens synthetic telescope data in the real window and saves screenshots (run under Xvfb).
tasks.register<JavaExec>("demo") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("app.fitsmate.desktop.DemoKt")
    args(layout.buildDirectory.dir("demo-data").get().asFile.path, layout.buildDirectory.dir("screenshots").get().asFile.path)
}

// The same subs in a folder the user named themselves, opened as on a Windows PC.
tasks.register<JavaExec>("demoPlainFolder") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("app.fitsmate.desktop.DemoPlainFolderKt")
    args(layout.buildDirectory.dir("demo-data").get().asFile.path, layout.buildDirectory.dir("screenshots").get().asFile.path)
}

// Windows CI: updates a copy of the app folder from the latest release's ZIP.
tasks.register<JavaExec>("updaterCheck") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("app.fitsmate.desktop.UpdaterCheckKt")
    args(project.findProperty("appDir")?.toString() ?: "", project.findProperty("expectFile")?.toString() ?: "")
}

// A messy hand-grown archive: the Library, and building a clean archive from it.
tasks.register<JavaExec>("demoLibrary") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("app.fitsmate.desktop.DemoLibraryKt")
    args(layout.buildDirectory.dir("demo-data").get().asFile.path, layout.buildDirectory.dir("screenshots").get().asFile.path)
}

// The Star Archive server as the phone uses it: pass code, upload, filing, Library, stacking.
tasks.register<JavaExec>("demoServer") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("app.fitsmate.desktop.DemoServerKt")
    args(layout.buildDirectory.dir("demo-data").get().asFile.path, layout.buildDirectory.dir("screenshots").get().asFile.path)
}

// Star Archive backup: full, differential, restore, and the backup panel.
tasks.register<JavaExec>("demoBackup") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("app.fitsmate.desktop.DemoBackupKt")
    args(layout.buildDirectory.dir("demo-data").get().asFile.path, layout.buildDirectory.dir("screenshots").get().asFile.path)
}

// FitsMate's SASpro driver against a real Seti Astro Suite Pro: -PsasPro=<its folder> [-PrcAstro=<rc-astro.exe>].
tasks.register<JavaExec>("sasProCheck") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("app.fitsmate.desktop.SasProCheckKt")
    args(project.findProperty("sasPro")?.toString() ?: "", layout.buildDirectory.dir("saspro-check").get().asFile.path, project.findProperty("rcAstro")?.toString() ?: "")
}

// The workflow builder: a workflow of Siril, GraXpert and StarNet boxes runs, re-runs from a change, and its page.
tasks.register<JavaExec>("demoWorkflows") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("app.fitsmate.desktop.DemoWorkflowsKt")
    args(layout.buildDirectory.dir("demo-data").get().asFile.path, layout.buildDirectory.dir("screenshots").get().asFile.path)
}

// The web gallery and the profile: a Library of six objects, the gallery built from it, and both pages.
tasks.register<JavaExec>("demoGallery") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("app.fitsmate.desktop.DemoGalleryKt")
    args(layout.buildDirectory.dir("demo-data").get().asFile.path, layout.buildDirectory.dir("screenshots").get().asFile.path, project.findProperty("galleryPictures")?.toString() ?: "")
}

// One FitsMate at a time, and (on Windows, -PappDir=<app folder>) the Start with Windows Run key.
tasks.register<JavaExec>("startupCheck") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("app.fitsmate.desktop.StartupCheckKt")
    args(project.findProperty("appDir")?.toString() ?: "")
}
