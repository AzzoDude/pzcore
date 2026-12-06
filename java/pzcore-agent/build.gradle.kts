plugins {
    java
}

group = "io.pzcore"
version = "0.1.0"

repositories {
    mavenCentral()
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
            "Main-Class" to "io.pzcore.launcher.LauncherSync",
            "Premain-Class" to "io.pzcore.agent.PzCoreAgent",
            "Agent-Class" to "io.pzcore.agent.PzCoreAgent",
            "Can-Retransform-Classes" to "true",
            "Can-Redefine-Classes" to "true",
            "Implementation-Title" to "PzCore",
            "Implementation-Version" to project.version.toString()
        )
    }

    // The agent is self-contained: it only uses java.base (classfile API, FFM).
}

tasks.register<JavaExec>("runPlain") {
    group = "application"
    description = "Runs the plain FFM test"
    dependsOn(tasks.named("classes"))
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("io.pzcore.agent.PzCoreMain")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

tasks.register<JavaExec>("runAgent") {
    group = "application"
    description = "Runs the FFM test with -javaagent"
    dependsOn(tasks.jar)
    classpath = files(tasks.jar.flatMap { it.archiveFile })
    mainClass.set("io.pzcore.agent.PzCoreMain")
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

/**
 * Applies every registered patch to the real game classes. A patch that
 * throws is silently discarded by the JVM at runtime, so this catches broken
 * transforms before they turn into no-ops in game.
 *
 * <p>verifyPatches also compares the sha256 of every patched class against
 * build/verify/baseline.txt, so refactors must be byte-identical.
 */
val baselinePath = layout.buildDirectory.file("verify/baseline.txt")
    .map { it.asFile.absolutePath }

tasks.register<JavaExec>("verifyPatches") {
    group = "verification"
    description = "Applies every class patch to the installed Project Zomboid jar"
    dependsOn(tasks.named("classes"))
    val gameJar = providers.environmentVariable("PZ_GAME_JAR").orElse(
        "C:/Program Files (x86)/Steam/steamapps/common/ProjectZomboid/projectzomboid.jar"
    )
    // The game jar is both the input and a classpath entry: the classfile API
    // resolves referenced game types when it writes stack maps.
    classpath = sourceSets.main.get().runtimeClasspath + files(gameJar)
    mainClass.set("io.pzcore.verify.VerifyPatches")
    argumentProviders.add(CommandLineArgumentProvider { listOf(gameJar.get(), "--check", baselinePath.get()) })
    onlyIf { file(gameJar.get()).exists() }
    notCompatibleWithConfigurationCache("Resolves the game jar path at execution time")
}

tasks.register<JavaExec>("updateBaseline") {
    group = "verification"
    description = "Records sha256 of every patched class into build/verify/baseline.txt"
    dependsOn(tasks.named("classes"))
    val gameJar = providers.environmentVariable("PZ_GAME_JAR").orElse(
        "C:/Program Files (x86)/Steam/steamapps/common/ProjectZomboid/projectzomboid.jar"
    )
    classpath = sourceSets.main.get().runtimeClasspath + files(gameJar)
    mainClass.set("io.pzcore.verify.VerifyPatches")
    argumentProviders.add(CommandLineArgumentProvider { listOf(gameJar.get(), "--write", baselinePath.get()) })
    onlyIf { file(gameJar.get()).exists() }
    notCompatibleWithConfigurationCache("Resolves the game jar path at execution time")
}
