plugins {
    java
}

group = "io.pzcore"
version = "0.1.0"

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.ow2.asm:asm:9.8")
    implementation("org.ow2.asm:asm-tree:9.8")
}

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

val nativeRoot = rootProject.layout.projectDirectory.dir("native")
val nativeBaseline = rootProject.layout.projectDirectory.file(
    "native/$nativePlatform-$nativeArch/$nativeFileName"
)
// Bundle every CPU variant that was built: windows-x86_64, -v2, -v3, -v4.
val nativePattern = "$nativePlatform-$nativeArch*/$nativeFileName"

if (!nativeBaseline.asFile.exists()) {
    throw GradleException(
        "Missing ${nativeBaseline.asFile}. " +
            "Build it with cargo and copy it to java/native/..."
    )
}

tasks.processResources {
    from(nativeRoot) {
        into("native")
        include(nativePattern)
    }
}

tasks.jar {
    manifest {
        attributes(
            "Premain-Class" to "io.pzcore.PzCoreAgent",
            "Agent-Class" to "io.pzcore.PzCoreAgent",
            "Can-Retransform-Classes" to "true",
            "Can-Redefine-Classes" to "true",
            "Implementation-Title" to "PzCore",
            "Implementation-Version" to project.version.toString()
        )
    }

    // Agent JAR must be self-contained (ASM is required at runtime).
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from({
        configurations.runtimeClasspath.get()
            .filter { it.exists() }
            .map { if (it.isDirectory) it else zipTree(it) }
    }) {
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    }
}

tasks.register<JavaExec>("runPlain") {
    group = "application"
    description = "Runs the plain FFM test"
    dependsOn(tasks.named("classes"))
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("io.pzcore.PzCoreMain")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

tasks.register<JavaExec>("runAgent") {
    group = "application"
    description = "Runs the FFM test with -javaagent"
    dependsOn(tasks.jar)
    classpath = files(tasks.jar.flatMap { it.archiveFile })
    mainClass.set("io.pzcore.PzCoreMain")
    jvmArgs(
        "-javaagent:${tasks.jar.get().archiveFile.get().asFile.absolutePath}",
        "--enable-native-access=ALL-UNNAMED"
    )
}

tasks.register<Copy>("distAgent") {
    group = "distribution"
    description = "Creates build/dist/pzcore-agent.jar"
    dependsOn(tasks.jar)
    from(tasks.jar.flatMap { it.archiveFile })
    into(layout.buildDirectory.dir("dist"))
    rename { "pzcore-agent.jar" }
}
