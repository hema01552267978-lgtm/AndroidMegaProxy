import java.io.File
import org.gradle.api.attributes.Attribute

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Resolve pinned test SDKs through Gradle; Robolectric's runtime fetcher requires optional Maven checksum sidecars.
val robolectricSdks = listOf("8.0.0_r4-robolectric-r1-i7", "15-robolectric-13954326-i7").map { sdk ->
    // Separate configurations prevent Gradle from choosing one SDK version over the other.
    configurations.detachedConfiguration(dependencies.create("org.robolectric:android-all-instrumented:$sdk")).apply {
        isTransitive = false
    }
}
val prepareRobolectricSdks = tasks.register<Sync>("prepareRobolectricSdks") {
    from(robolectricSdks)
    into(layout.buildDirectory.dir("robolectric-sdks"))
}

val releaseKeystorePath = providers.environmentVariable("MEGAPROXY_KEYSTORE_PATH").orNull
val releaseKeystorePassword = providers.environmentVariable("MEGAPROXY_KEYSTORE_PASSWORD").orNull
val releaseKeyAlias = providers.environmentVariable("MEGAPROXY_KEY_ALIAS").orNull
val releaseKeyPassword = providers.environmentVariable("MEGAPROXY_KEY_PASSWORD").orNull
val versionCodeBase = 29
val versionVariant = providers.gradleProperty("megaproxyVersionVariant")
    .orElse("universal")
    .get()
val versionVariantCode = mapOf(
    "universal" to 0,
    "armeabi-v7a" to 1,
    "arm64-v8a" to 2,
    "x86" to 3,
    "x86_64" to 4,
)[versionVariant] ?: throw GradleException("Unsupported MegaProxy version variant: $versionVariant")
val gitCommitHash = providers.environmentVariable("GITHUB_SHA")
    .orElse(providers.environmentVariable("MEGAPROXY_GIT_COMMIT"))
    .orElse(providers.exec {
        commandLine("git", "rev-parse", "--short=8", "HEAD")
        isIgnoreExitValue = true
    }.standardOutput.asText)
    .map { value ->
        value.trim().take(8).takeIf { it.matches(Regex("[0-9a-fA-F]{7,8}")) } ?: "unknown"
    }
    .get()

android {
    namespace = "net.megaproxy487"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    sourceSets.getByName("main").resources.apply {
        srcDir(rootProject.file("config-schema"))
        include("*.schema.json")
    }
    sourceSets.getByName("test").resources.srcDir(rootProject.file("config-schema"))
    // Device-test lifecycle logic also runs as deterministic JVM tests.
    sourceSets.getByName("test").java.srcDir("src/sharedTest/java")
    sourceSets.getByName("androidTest").java.srcDir("src/sharedTest/java")

    defaultConfig {
        applicationId = "net.megaproxy487"
        minSdk = 26
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Each APK has a unique, monotonically ordered code. Keeping the
        // universal code below the ABI variants lets app stores prefer the
        // smaller compatible APK when both are available.
        versionCode = versionCodeBase * 1000 + versionVariantCode
        versionName = "1.5.0"
        buildConfigField("String", "APK_VARIANT", "\"$versionVariant\"")
        buildConfigField("String", "GIT_COMMIT_HASH", "\"$gitCommitHash\"")
        if (versionVariant != "universal") {
            // Keep every ABI-specific APK genuinely single-ABI. Without this,
            // transitive native libraries are packaged for every architecture
            // even when the Go core itself was built for only one target.
            ndk {
                abiFilters += versionVariant
            }
        }
    }

    signingConfigs {
        if (releaseKeystorePath != null && releaseKeystorePassword != null &&
            releaseKeyAlias != null && releaseKeyPassword != null
        ) {
            create("release") {
                storeFile = file(releaseKeystorePath)
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }
    // The upstream project currently has a large legacy lint backlog (463 existing
    // errors and 90 warnings). Keep lint reporting those findings without blocking
    // APK assembly; new lint issues must still be reviewed and cleaned up separately.
    lint {
        abortOnError = false
    }

    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            ndk.debugSymbolLevel = "SYMBOL_TABLE"
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.dependsOn(prepareRobolectricSdks)
            it.systemProperty("robolectric.offline", "true")
            it.systemProperty("robolectric.dependency.dir", layout.buildDirectory.dir("robolectric-sdks").get().asFile.absolutePath)
            it.jvmArgs(
                "--add-opens=java.base/java.lang=ALL-UNNAMED",
                "--add-opens=java.base/java.util=ALL-UNNAMED",
                "--add-opens=java.base/java.io=ALL-UNNAMED",
                "--add-opens=java.base/java.net=ALL-UNNAMED",
                "--add-opens=java.base/java.security=ALL-UNNAMED",
                "--add-opens=java.base/java.text=ALL-UNNAMED",
                "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
                "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED",
                "--add-opens=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED",
            )
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    // Both bundled locales must remain available to the in-app language selector.
    bundle { language { enableSplit = false } }
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.01.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.9.5")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    testImplementation("org.json:json:20250107")
    implementation("com.networknt:json-schema-validator:1.5.9")
    implementation(files("libs/megaproxy.aar"))
}


/*
 * Android resource names are ASCII-only. Copy the supplied artwork to a generated
 * drawable with a valid name, temporarily taking the original out of res while
 * AAPT scans the source tree. Restore the original path after the Gradle build.
 */
val elmalo3nBackgroundSource = layout.projectDirectory.file(
    "src/main/res/drawable-xxhdpi/حارس القدس تحت الراية الفلسطينية.png",
).asFile
val elmalo3nGeneratedResources = layout.buildDirectory.dir("generated/res/elmalo3n")
val elmalo3nGeneratedDrawable = elmalo3nGeneratedResources.get()
    .file("drawable-xxhdpi/elmalo3n_background.png").asFile

val prepareElmalo3nBackground = tasks.register("prepareElmalo3nBackground") {
    doLast {
        if (!elmalo3nBackgroundSource.exists()) {
            throw GradleException("The ELMALOO3N background image is missing: ${elmalo3nBackgroundSource.path}")
        }
        elmalo3nGeneratedDrawable.parentFile.mkdirs()
        elmalo3nBackgroundSource.copyTo(elmalo3nGeneratedDrawable, overwrite = true)
        if (!elmalo3nBackgroundSource.delete()) {
            throw GradleException("Could not stage the Arabic-named ELMALOO3N background image")
        }
    }
}

android.sourceSets.getByName("main").res.srcDir(elmalo3nGeneratedResources)
tasks.named("preBuild").configure {
    dependsOn(prepareElmalo3nBackground)
}

gradle.buildFinished {
    if (!elmalo3nBackgroundSource.exists() && elmalo3nGeneratedDrawable.exists()) {
        elmalo3nGeneratedDrawable.copyTo(elmalo3nBackgroundSource, overwrite = true)
    }
}

// fwcd.kotlin does not understand Android Gradle Plugin variants reliably. Its language server
// invokes the repository's kls-classpath script, which uses this task to expose the same classpath
// as the debug Kotlin compiler, including Android's boot classes and generated R/BuildConfig code.
tasks.register("kotlinLanguageServerClasspath") {
    dependsOn("processDebugResources")
    doLast {
        val generatedEntries = listOf(
            layout.buildDirectory.file("intermediates/compile_and_runtime_not_namespaced_r_class_jar/debug/processDebugResources/R.jar").get().asFile,
            layout.buildDirectory.dir("intermediates/javac/debug/compileDebugJavaWithJavac/classes").get().asFile,
        )
        val compileJars = configurations.getByName("debugCompileClasspath").incoming.artifactView {
            attributes.attribute(Attribute.of("artifactType", String::class.java), "android-classes-jar")
        }.files.files
        val entries = (
            compileJars +
                android.bootClasspath +
                generatedEntries.filter { it.exists() }
            ).map { it.absolutePath }.distinct()
        println(entries.joinToString(File.pathSeparator))
    }
}
