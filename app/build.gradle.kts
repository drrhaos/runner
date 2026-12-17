import java.io.FileInputStream
import java.util.Properties
import org.gradle.api.tasks.testing.Test
import org.gradle.testing.jacoco.plugins.JacocoTaskExtension
import org.gradle.testing.jacoco.tasks.JacocoReport

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ksp)
    alias(libs.plugins.androidx.room)
    alias(libs.plugins.androidx.navigation.safeargs)
    alias(libs.plugins.aboutlibraries)
    id("jacoco")
}

/** The last two digits of a release's versionCode, above all of its alphas */
val RELEASE_STAGE = 99

/**
 * Monotonic versionCode from a release versionName MAJOR.MINOR.PATCH[aN]
 * (CI strips the tag prefix: v.0.1.8a1 → 0.1.8a1). The aN suffix is alpha N of the coming
 * version, so it sorts below it: 0.1.8a1 → 10801, 0.1.8a2 → 10802, 0.1.8 → 10899.
 * Releases up to 0.1.7 used PATCH*100 (0.1.7 → 10700), which every later code is above.
 * Fails the build on any other shape so a release can never ship with versionCode 1.
 */
/**
 * The BCP 47 tag of a values folder's language qualifier ("ru", "pt-rBR" → "pt-BR",
 * "b+sr+Latn" → "sr-Latn"); null for qualifiers that are not a language ("night", "car").
 */
fun languageTagOf(qualifier: String): String? {
    val first = qualifier.substringBefore('-')
    return when {
        qualifier.startsWith("b+") -> qualifier.removePrefix("b+").substringBefore('-').replace('+', '-')
        // "car" is the only three-letter qualifier that is not a language
        Regex("[a-z]{2,3}").matches(first) && first != "car" -> {
            val region = Regex("""^[a-z]{2,3}-r([A-Z]{2}|\d{3})(?:-|$)""").find(qualifier)?.groupValues?.get(1)
            if (region != null) "$first-$region" else first
        }
        else -> null
    }
}

fun versionCodeFromName(name: String): Int {
    val match = requireNotNull(Regex("""^(\d+)\.(\d+)\.(\d+)(?:a(\d+))?$""").matchEntire(name)) {
        "versionName '$name' must look like MAJOR.MINOR.PATCH or MAJOR.MINOR.PATCHaN"
    }
    val (major, minor, patch) = match.destructured.toList().take(3).map { it.toInt() }
    val alpha = match.groupValues[4].toIntOrNull()
    require(minor < 100 && patch < 100) {
        "versionName '$name': minor and patch number must be < 100"
    }
    require(alpha == null || alpha in 1..RELEASE_STAGE - 1) {
        "versionName '$name': alpha number must be 1..${RELEASE_STAGE - 1}"
    }
    return major * 1_000_000 + minor * 10_000 + patch * 100 + (alpha ?: RELEASE_STAGE)
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
val hasReleaseKeystore = keystorePropertiesFile.exists().also { exists ->
    if (exists) {
        keystoreProperties.load(FileInputStream(keystorePropertiesFile))
    }
}

android {
    namespace = "com.runner.academy"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.runner.academy"
        minSdk = 26
        targetSdk = 36
        // Local builds pass neither property and keep 1 / "1.0".
        val releaseVersionName = project.findProperty("versionName") as String?
        versionCode = (project.findProperty("versionCode") as String?)?.toIntOrNull()
            ?: releaseVersionName?.let(::versionCodeFromName)
            ?: 1
        versionName = releaseVersionName ?: "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // The app's languages for the in-app picker: the base one (res/resources.properties),
        // then one per res/values-<qualifier>/strings.xml — a new translation needs no code.
        val appLanguages = listOf("en") + file("src/main/res").listFiles().orEmpty()
            .filter { it.name.startsWith("values-") && it.resolve("strings.xml").isFile }
            .mapNotNull { languageTagOf(it.name.removePrefix("values-")) }
            .sorted()
        buildConfigField(
            "String[]", "APP_LANGUAGES",
            appLanguages.joinToString(prefix = "{", postfix = "}") { "\"$it\"" }
        )
    }

    // Android 13+ lists the app's languages in system settings (from the same res folders)
    androidResources {
        generateLocaleConfig = true
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties["storeFile"] as String)
                storePassword = keystoreProperties["storePassword"] as String
                keyAlias = keystoreProperties["keyAlias"] as String
                keyPassword = keystoreProperties["keyPassword"] as String
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            enableUnitTestCoverage = true
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        viewBinding = true
        // BuildConfig.DEBUG: GPS diagnostics exist in debug builds only
        buildConfig = true
    }

    // AGP embeds a dependency list encrypted with a Google key into APK/AAB; it is only
    // readable by Google Play and breaks F-Droid / IzzyOnDroid reproducible-build checks.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    sourceSets {
        getByName("androidTest").assets.srcDir("$projectDir/schemas")
        // JVM migration tests build old databases from the exported schemas (classpath resources):
        // Robolectric does not see test-only assets, so MigrationTestHelper cannot run there
        getByName("test").resources.srcDir("$projectDir/schemas")
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
        warningsAsErrors = false
        // checkDependencies scans all AARs and is very slow on shared/network FS
        checkDependencies = false
        quiet = false
        // A partial translation is welcome: the missing strings show in English
        warning += "MissingTranslation"
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

// Open-source licenses screen (Settings). Offline: no network at build time (F-Droid).
// config/aboutlibraries adds what has no POM (Material Icons, OSM data) or a POM without
// a license (MPAndroidChart from JitPack).
aboutLibraries {
    configPath = "config/aboutlibraries"
    offlineMode = true
    // A build timestamp would make the APK differ on every build (reproducible builds)
    excludeFields = arrayOf("generated")
}

dependencies {

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.lifecycle.livedata.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.navigation.fragment.ktx)
    implementation(libs.androidx.navigation.ui.ktx)
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")

    // Room database (KSP — avoids kapt "options were not recognized" warnings)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.room.paging)
    ksp(libs.androidx.room.compiler)
    androidTestImplementation(libs.androidx.room.testing)

    // Background import of workouts (survives leaving the screen and process death)
    implementation(libs.androidx.work.runtime.ktx)

    // Paging
    implementation(libs.androidx.paging.runtime)

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // Maps and location
    implementation("org.osmdroid:osmdroid-android:6.1.18")
    implementation("androidx.fragment:fragment-ktx:1.6.2")
    androidTestImplementation("androidx.fragment:fragment-testing:1.6.2")
    // Since fragment 1.6 the EmptyFragmentActivity used by launchFragmentInContainer lives in a
    // separate artifact that must be merged into the app under test
    debugImplementation("androidx.fragment:fragment-testing-manifest:1.6.2")

    // Permissions / SAF
    implementation("androidx.activity:activity-ktx:1.8.2")
    implementation("androidx.documentfile:documentfile:1.0.1")

    // JSON serialization
    implementation("com.google.code.gson:gson:2.10.1")

    // Charts
    implementation("com.github.PhilJay:MPAndroidChart:v3.1.0")

    // Open-source licenses screen: reads the list the aboutlibraries plugin generates
    implementation(libs.aboutlibraries.core)

    // Unit testing
    testImplementation(libs.junit)
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.7.3")
    testImplementation("androidx.arch.core:core-testing:2.2.0")
    testImplementation(libs.androidx.work.testing)
    testImplementation("org.robolectric:robolectric:4.12")
    testImplementation("androidx.test:core:1.5.0")
    // Android testing
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation("androidx.test:rules:1.5.0")
}

jacoco {
    toolVersion = "0.8.11"
}

tasks.withType<Test>().configureEach {
    configure<JacocoTaskExtension> {
        isIncludeNoLocationClasses = true
        excludes = listOf("jdk.internal.*")
    }
}

tasks.register<JacocoReport>("jacocoTestReport") {
    dependsOn("testDebugUnitTest")

    reports {
        xml.required.set(true)
        html.required.set(true)
    }

    val debugTree = fileTree("${layout.buildDirectory.get()}/tmp/kotlin-classes/debug") {
        exclude(
            "**/R.class",
            "**/R\$*.class",
            "**/BuildConfig.*",
            "**/Manifest*.*",
            "**/*Test*.*",
            "android/**/*.*",
            "**/databinding/**/*.*",
            "**/generated/**/*.*"
        )
    }

    val kotlinDebugTree = fileTree("${layout.buildDirectory.get()}/tmp/kotlin-classes/debug")
    val javaDebugTree = fileTree("${layout.buildDirectory.get()}/intermediates/javac/debug/classes")

    classDirectories.setFrom(files(debugTree, kotlinDebugTree, javaDebugTree))
    sourceDirectories.setFrom(files("src/main/java", "src/main/kotlin"))
    executionData.setFrom(
        fileTree(layout.buildDirectory.get()) {
            include("outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec")
            include("jacoco/testDebugUnitTest.exec")
        }
    )
}
