import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    api("commons-net:commons-net:3.11.1")
    // SMB2/3 client for the Seestar's "EMMC Images" share.
    api("com.hierynomus:smbj:0.13.0")
    // org.json ships inside Android itself, so the core only compiles against it.
    compileOnly("org.json:json:20240303")
    testImplementation("org.json:json:20240303")
    testImplementation(kotlin("test"))
    testImplementation("org.mockftpserver:MockFtpServer:3.2.0")
    testRuntimeOnly("org.slf4j:slf4j-nop:2.0.16")
}

tasks.test { useJUnitPlatform() }
