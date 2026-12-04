plugins {
    java
}

group = "io.pzcore"
version = "0.1.0"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

val osName = System.getProperty("os.name").lowercase()
val osArch = System.getProperty("os.arch").lowercase()

val nativePlatform = when {
    osName.contains("win") -> "windows"
    osName.contains("mac") || osName.contains("darwin") -> "macos"
    else -> "linux"
}

val nativeArch = when (osArch) {
    "amd64", "x86_64", "x86-64" -> "x86_64"
    "aarch64", "arm64" -> "aarch64"
    else -> osArch
}

val nativeFileName = when (nativePlatform) {
    "windows" -> "pzcore.dll"
    "macos" -> "libpzcore.dylib"
    else -> "libpzcore.so"
}

val nativeFile = rootProject.layout.projectDirectory.file(
    "native/$nativePlatform-$nativeArch/$nativeFileName"
)

tasks.processResources {
    doFirst {
        if (!nativeFile.asFile.exists()) {
            throw GradleException(
                "Missing ${nativeFile.asFile}. " +
                "Build it with cargo and copy it to java/native/..."
            )
        }
    }

    from(nativeFile) {
        into("native/$nativePlatform-$nativeArch")
    }
}

tasks.register<JavaExec>("hello") {
    group = "application"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("io.pzcore.spike.Hello")
}

tasks.register<JavaExec>("runPlain") {
    group = "application"
    description = "Runs the plain FFM test"
    dependsOn(tasks.named("classes"))
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("io.pzcore.spike.FfmMain")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}