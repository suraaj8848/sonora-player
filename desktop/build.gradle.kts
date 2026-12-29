import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

val appVersion = (findProperty("appVersion") as String?) ?: "0.8.1"
val appCode = (findProperty("code") as String?) ?: "14"

kotlin {
    jvmToolchain(21)
    sourceSets["main"].kotlin.setSrcDirs(listOf("src", "../shared/src"))
    sourceSets["main"].resources.setSrcDirs(listOf("res", "../android/app/src/main/res/font"))
    sourceSets["test"].kotlin.setSrcDirs(listOf("test", "../shared/test"))
    compilerOptions { optIn.addAll("androidx.compose.material3.ExperimentalMaterial3Api", "androidx.compose.foundation.layout.ExperimentalLayoutApi") }
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.material3:material3:1.13.0")
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    implementation("io.coil-kt.coil3:coil-compose:3.7.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.7.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("com.squareup.okhttp3:okhttp-tls:5.5.1")
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.2")
    implementation("org.json:json:20261213")
    implementation("org.xerial:sqlite-jdbc:3.55.0.0")
    implementation("net.java.dev.jna:jna:5.19.1")
    implementation("com.google.zxing:core:3.6.0")
    implementation("com.github.hypfvieh:dbus-java-core:5.2.2")
    implementation("com.github.hypfvieh:dbus-java-transport-native-unixsocket:5.2.2")
    runtimeOnly("org.slf4j:slf4j-nop:2.0.17")
    testImplementation("junit:junit:4.13.2")
    testImplementation(compose.desktop.uiTestJUnit4)
}

tasks.withType<Test> {
    maxHeapSize = "1g"
    outputs.upToDateWhen { false }
    // Never the owner's library, and never reachable from the network.
    val home = layout.buildDirectory.dir("test-home").get().asFile
    doFirst { home.deleteRecursively(); home.mkdirs() }
    environment("SONORA_HOME", home.path)
    environment("SONORA_BIND", "127.0.0.1")
    environment("SONORA_ADDRESS", "127.0.0.1")
    systemProperty("java.awt.headless", "true")
    systemProperty("kotlinx.coroutines.test.default_timeout", "3m")
    environment("SONORA_RESOURCES", file("resources/linux-x64").path)
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

compose.desktop.application {
    mainClass = "app.sonora.player.MainKt"
    jvmArgs += listOf(
        // Small and quick to give memory back. The heavy work happens in Rust and ffmpeg, so the big compiler is not missed.
        "-Xms24m", "-Xmx256m", "-XX:+UseSerialGC", "-XX:MinHeapFreeRatio=10", "-XX:MaxHeapFreeRatio=20", "-XX:TieredStopAtLevel=1",
        "-XX:+UnlockExperimentalVMOptions", "-XX:+UnlockDiagnosticVMOptions", "-XX:TrimNativeHeapInterval=5000",
        "-Dsonora.version=$appVersion", "-Dsonora.code=$appCode", "--enable-native-access=ALL-UNNAMED", "--add-opens=java.desktop/sun.awt.X11=ALL-UNNAMED", "--add-opens=java.desktop/sun.awt=ALL-UNNAMED")
    nativeDistributions {
        targetFormats(TargetFormat.Deb)
        packageName = "sonora"
        packageVersion = appVersion
        description = "Music player that syncs with your phone over Wi-Fi"
        vendor = "Sonora"
        appResourcesRootDir.set(file("resources"))
        modules("java.sql", "java.naming", "java.management", "jdk.httpserver", "jdk.crypto.ec", "jdk.unsupported", "jdk.security.auth", "java.instrument")
        linux {
            iconFile.set(file("icon.png"))
            menuGroup = "AudioVideo;Audio;Player"
            shortcut = true
            debMaintainer = "owner@localhost"
            appCategory = "sound"
        }
    }
}

/** For tests/wifi.py, which starts the link code outside Gradle. */
tasks.register("testClasspath") {
    dependsOn("testClasses")
    val path = sourceSets["test"].runtimeClasspath
    val out = layout.buildDirectory.file("test-classpath.txt")
    doLast { out.get().asFile.writeText(path.asPath) }
}

// The Windows app needs the same libraries, but the drawing library made for Windows.
fun forWindows(name: String, vararg from: String) = configurations.create(name) {
    from.forEach { extendsFrom(configurations[it]) }
    isCanBeConsumed = false
    attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME)) }
    exclude("org.jetbrains.compose.desktop", "desktop-jvm-linux-x64")
    exclude("org.jetbrains.skiko", "skiko-awt-runtime-linux-x64")
    // Only for the media keys of Linux.
    exclude("com.github.hypfvieh")
    dependencies.add(project.dependencies.create("org.jetbrains.compose.desktop:desktop-jvm-windows-x64:1.13.0"))
}
/** Puts the jars in one folder. Some have the same name, so each gets a number, which also keeps their order. */
abstract class Jars : DefaultTask() {
    @get:InputFiles abstract val jars: ConfigurableFileCollection
    @get:OutputDirectory abstract val to: DirectoryProperty
    @TaskAction fun copy() {
        val dir = to.get().asFile.apply { deleteRecursively(); mkdirs() }
        jars.files.filter { it.exists() }.forEachIndexed { i, f -> f.copyRecursively(File(dir, "%03d-%s".format(i, f.name)), true) }
    }
}
/** What `windows/make.sh` turns into the installer. */
tasks.register<Jars>("windowsFiles") { jars.from(tasks.named("jar"), forWindows("windowsLibs", "implementation", "runtimeOnly")); to.set(layout.buildDirectory.dir("windows-libs")) }
tasks.register<Jars>("windowsTests") { jars.from(sourceSets["test"].output, tasks.named("jar"), forWindows("windowsTestLibs", "testImplementation", "testRuntimeOnly", "implementation", "runtimeOnly")); to.set(layout.buildDirectory.dir("windows-tests")) }
