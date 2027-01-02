plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.yassernull.robiangameturbo"
    ndkVersion = "29.0.14206865"
    compileSdk {
        version =
            release(36) {
                minorApiLevel = 1
            }
    }

    defaultConfig {
        applicationId = "com.yassernull.robiangameturbo"
        minSdk = 23
        targetSdk = 36
        versionCode = 2
        versionName = "1.1.0"
        multiDexEnabled = true
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Every architecture, or only those of -PappAbi=arm64-v8a[,...] (Bcore reads it too).
        providers.gradleProperty("appAbi").orNull?.let { ndk.abiFilters.addAll(it.split(",")) }
    }

    buildTypes {
        debug {
            // Virtual guests share this process. A debuggable host enables ART CheckJNI
            // for release games and can abort on JNI calls they normally make successfully.
            isDebuggable = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        aidl = true
    }
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
    sourceSets["androidTest"].jniLibs.directories.add("build/virtual-blur-test-jni")
    sourceSets["main"].jniLibs.directories.add("build/tracer-jni")
}

dependencies {
    implementation(project(":Bcore"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    // libsu
    implementation(libs.libsu.core)
    implementation(libs.libsu.service)
    implementation(libs.libsu.nio)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    // Glass look of the in-game menu
    implementation(libs.backdrop)
    // Signs the games patched on the phone
    implementation(libs.apksig)

    testImplementation(libs.junit)
    // Android's own org.json is only a stub in unit tests.
    testImplementation(libs.json)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
}

val virtualBlurTestLibrary by tasks.registering(Exec::class) {
    inputs.files("src/androidTest/cpp/build.py", "src/androidTest/cpp/blur_vulkan_test.cpp")
    outputs.dir(layout.buildDirectory.dir("virtual-blur-test-jni"))
    commandLine(
        "python",
        file("src/androidTest/cpp/build.py"),
        "--output",
        layout.buildDirectory
            .dir("virtual-blur-test-jni")
            .get()
            .asFile,
    )
}
val tracerExecutable by tasks.registering(Exec::class) {
    inputs.dir("src/main/cpp/tracer")
    outputs.dir(layout.buildDirectory.dir("tracer-jni"))
    commandLine(
        "python",
        file("src/main/cpp/tracer/build.py"),
        "--output",
        layout.buildDirectory
            .dir("tracer-jni")
            .get()
            .asFile,
    )
}

// The engine and the classes that go into the games the app patches.
abstract class PatchParts : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Internal
    abstract val script: RegularFileProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @get:Inject
    abstract val process: ExecOperations

    @TaskAction
    fun build() {
        process.exec {
            environment("PATH", "${System.getProperty("java.home")}/bin${File.pathSeparator}${System.getenv("PATH")}")
            commandLine("python", script.get().asFile, "--output", output.get().asFile)
        }
    }
}
val patchParts by tasks.registering(PatchParts::class) {
    val root = rootProject.layout.projectDirectory
    script = root.file("tools/apk_patch/build_parts.py")
    sources.from(root.dir("tools/apk_patch").asFileTree.matching { include("*.py", "java/**", "native/**") })
    sources.from(root.dir("engine"))
    sources.from(root.dir("blackbox/Bcore/src/main/cpp").asFileTree.matching { include("Utils/HookGate.*", "Dobby/**") })
}
androidComponents.onVariants { it.sources.assets?.addGeneratedSourceDirectory(patchParts, PatchParts::output) }
val tracerNativeTest by tasks.registering(Exec::class) {
    inputs.dir("src/main/cpp/tracer")
    inputs.file("src/test/cpp/tracer_test.cpp")
    commandLine("python", file("src/main/cpp/tracer/build.py"), "--test")
}
tasks.configureEach {
    if (name.startsWith("merge") && name.endsWith("AndroidTestJniLibFolders")) dependsOn(virtualBlurTestLibrary)
    if (name.startsWith("merge") && name.endsWith("JniLibFolders") && !name.endsWith("AndroidTestJniLibFolders")) dependsOn(tracerExecutable)
}
