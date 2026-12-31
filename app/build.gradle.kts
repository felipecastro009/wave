plugins {
    alias(libs.plugins.android)
    alias(libs.plugins.compose)
    alias(libs.plugins.serialization)
    alias(libs.plugins.ksp)
}

androidComponents {
    onVariants(selector().withBuildType("rcIntegrated")) { variant ->
        variant.outputs.forEach { it.versionCode.set(27) }
    }
}

/** Where a real release is published. Anything else in `waveUpdaterRepo` is a QA channel. */
val PRODUCTION_UPDATER_REPO = "felipecastro009/wave"

/**
 * The repository the in-app updater reads releases from.
 *
 * Production by default; a QA build points at a throwaway channel with
 * `-PwaveUpdaterRepo=owner/name`, and the download allowlist follows it.
 */
val updaterRepo: String = providers.gradleProperty("waveUpdaterRepo").orNull
    ?.takeIf { it.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) }
    ?: PRODUCTION_UPDATER_REPO

val isProductionChannel = updaterRepo == PRODUCTION_UPDATER_REPO

android {
    namespace = "com.wave.music"
    compileSdk = 37
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "com.wave.music"
        manifestPlaceholders["waveLabel"] = "Wave"
        minSdk = 26
        targetSdk = 36
        versionCode = 42
        versionName = "1.0.0-beta.25"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("boolean", "MB_PILOT", "false")
        buildConfigField("String", "MB_USER_AGENT", "\"\"")
        buildConfigField("boolean", "REAL_PLAYBACK", "true")
        buildConfigField("boolean", "YTM_PILOT", "true")
        buildConfigField("boolean", "QA_BLOCK_MUZO", "false")
        buildConfigField("boolean", "QA_BLOCK_GEMINI", "false")
        buildConfigField("boolean", "QA_AUDIT", "false")
        // The read switch of the event v2 columns (Fase 1 do motor). Off is the rollback: the build
        // still declares schema 7 and keeps writing the columns, and only stops reading them. See
        // `docs/research/recommendation-engine/20-implementation-roadmap.md`. The environment switch
        // is read here, not only in `debug`: a rollback nobody can ship as a release is not a
        // rollback. `WAVE_EVENT_V1=1` builds any variant with the reading off.
        val eventV1 = providers.environmentVariable("WAVE_EVENT_V1").orElse("").get() == "1"
        buildConfigField("boolean", "EVENT_V2", (!eventV1).toString())
        // Diagnostic lines under the WaveAudio tag for a build that is not `debug`. On in release:
        // the changelog promises the shipped build records a download, and the only way that is true
        // is to compile it in. The lines carry no URL, IP, token, cookie or raw media id, and they
        // leave the phone only when the person shares them.
        buildConfigField("boolean", "DIAG_LOG", "true")
        buildConfigField("boolean", "RC_PRIVATE", "false")
        buildConfigField("boolean", "QA_FAULTS", "false")
        buildConfigField("boolean", "IN_APP_UPDATER_ENABLED", "false")
        // Repository the in-app updater reads releases from, resolved at the top of this file.
        buildConfigField("String", "UPDATER_REPO", "\"$updaterRepo\"")
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // NewPipeExtractor uses Java APIs that need desugaring on Wave's minSdk 26.
        isCoreLibraryDesugaringEnabled = true
    }
    // Publication credentials stay outside Git. Without all four variables the public release is
    // intentionally unsigned; the debug-signed internal variant remains available for local QA.
    val releaseStoreFile = providers.environmentVariable("WAVE_RELEASE_STORE_FILE").orNull
    val releaseStorePassword = providers.environmentVariable("WAVE_RELEASE_STORE_PASSWORD").orNull
    val releaseKeyAlias = providers.environmentVariable("WAVE_RELEASE_KEY_ALIAS").orNull
    val releaseKeyPassword = providers.environmentVariable("WAVE_RELEASE_KEY_PASSWORD").orNull
    // The QA channel key is a *different* key with *different* variable names, on purpose. Signing a
    // public release with the test key is not recoverable: whoever installs that APK can never be
    // updated by a correctly signed one. Sharing the variable names made that a single sourced
    // environment away, so the two can no longer be confused.
    val qaStoreFile = providers.environmentVariable("WAVE_QA_STORE_FILE").orNull
    val qaStorePassword = providers.environmentVariable("WAVE_QA_STORE_PASSWORD").orNull
    val qaKeyAlias = providers.environmentVariable("WAVE_QA_KEY_ALIAS").orNull
    val qaKeyPassword = providers.environmentVariable("WAVE_QA_KEY_PASSWORD").orNull
    val productionKeyPresent = listOf(releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword)
        .none { it.isNullOrBlank() }
    val qaKeyPresent = listOf(qaStoreFile, qaStorePassword, qaKeyAlias, qaKeyPassword)
        .none { it.isNullOrBlank() }
    // Only a task that actually produces a release APK is worth refusing over; blocking a unit-test
    // run because a QA key is exported would teach people to ignore this check.
    val buildsARelease = gradle.startParameter.taskNames.any { task ->
        task.contains("Release", ignoreCase = true) || task.contains("publish", ignoreCase = true)
    }
    if (buildsARelease && !isProductionChannel && productionKeyPresent) {
        throw GradleException(
            "Este build é do canal de QA ($updaterRepo) e a chave de PRODUÇÃO está no ambiente. " +
                "Assinar um APK de QA com a chave de produção, ou o contrário, não tem conserto depois. " +
                "Remova WAVE_RELEASE_STORE_FILE, WAVE_RELEASE_STORE_PASSWORD, WAVE_RELEASE_KEY_ALIAS e " +
                "WAVE_RELEASE_KEY_PASSWORD, e use as variáveis WAVE_QA_*."
        )
    }
    if (buildsARelease && isProductionChannel && qaKeyPresent) {
        throw GradleException(
            "Este build é o de produção ($updaterRepo) e a chave de QA está no ambiente. " +
                "Remova WAVE_QA_STORE_FILE, WAVE_QA_STORE_PASSWORD, WAVE_QA_KEY_ALIAS e WAVE_QA_KEY_PASSWORD."
        )
    }
    signingConfigs {
        if (productionKeyPresent) {
            create("publishing") {
                storeFile = file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
        if (qaKeyPresent) {
            create("qaPublishing") {
                storeFile = file(qaStoreFile!!)
                storePassword = qaStorePassword
                keyAlias = qaKeyAlias
                keyPassword = qaKeyPassword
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
            // The channel decides the key, never the other way round. Public releases use the
            // external publication key when configured and never fall back to the debug key; a
            // build pointed at a QA channel uses the test key and nothing else.
            signingConfig = if (isProductionChannel) {
                signingConfigs.findByName("publishing")
            } else {
                signingConfigs.findByName("qaPublishing")
            }
            buildConfigField("boolean", "IN_APP_UPDATER_ENABLED", "true")
        }
        create("internal") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            buildConfigField("boolean", "IN_APP_UPDATER_ENABLED", "false")
        }
        // Isolated non-debug evaluation build for motion measurements. Uses the debug key so it
        // can be installed alongside the isolated debug QA app without touching com.wave.music.
        create("motion") {
            initWith(getByName("release"))
            applicationIdSuffix = ".motiontest"
            manifestPlaceholders["waveLabel"] = "Wave Motion"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            isProfileable = true
            buildConfigField("boolean", "QA_BLOCK_MUZO", "true")
            buildConfigField("boolean", "QA_BLOCK_GEMINI", "true")
            buildConfigField("boolean", "QA_FAULTS", "true")
            val motionAudit = providers.environmentVariable("WAVE_QA_AUDIT").orElse("").get() == "1"
            buildConfigField("boolean", "QA_AUDIT", motionAudit.toString())
            buildConfigField("boolean", "IN_APP_UPDATER_ENABLED", "false")
        }
        create("rcIntegrated") {
            initWith(getByName("release"))
            applicationIdSuffix = ".rcintegrated"
            versionNameSuffix = "-rc.1"
            manifestPlaceholders["waveLabel"] = "Wave RC1 Privado"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            buildConfigField("boolean", "RC_PRIVATE", "true")
            // On by default like the release: the RC is the build that explains itself on the phone,
            // and compiling the trail out left "Exportar diagnóstico" handing over an empty file.
            val diagLog = providers.gradleProperty("waveDiagLog").orNull != "false"
            buildConfigField("boolean", "DIAG_LOG", diagLog.toString())
            // Personal side-by-side build for validating real Gemini and Muzo behaviour with the
            // owner's own keys. It is not part of any automated run, so nothing spends on its own.
            buildConfigField("boolean", "QA_BLOCK_MUZO", "false")
            buildConfigField("boolean", "QA_BLOCK_GEMINI", "false")
            buildConfigField("boolean", "IN_APP_UPDATER_ENABLED", "false")
        }
        // MusicBrainz pilot (DEC-RAES-007) only in debug; the value is embedded in the debug APK and never printed.
        debug {
            // Paid sources and Gemini stay available in a normal debug build so real behaviour can be
            // validated by hand. The lockdown belongs to the isolated HTTPS seek lab, which builds with
            // `-PwaveSyncTest=true` and must never reach the external network or spend a key.
            val syncTestBuild = providers.gradleProperty("waveSyncTest").orNull == "true"
            buildConfigField("boolean", "QA_BLOCK_MUZO", syncTestBuild.toString())
            buildConfigField("boolean", "QA_BLOCK_GEMINI", syncTestBuild.toString())
            buildConfigField("boolean", "QA_AUDIT", "true")
            buildConfigField("boolean", "QA_FAULTS", "true")
            if (syncTestBuild) {
                applicationIdSuffix = ".synctest"
                // The id stays `com.wave.music.synctest`: the QA code asserts it, including the
                // guard that keeps the HTTPS lab out of any other build. Only the visible name
                // changes, so the package is findable in Settings next to the daily install.
                manifestPlaceholders["waveLabel"] = "rcsync"
            }
            val agent = providers.environmentVariable("WAVE_MB_USER_AGENT").orElse("").get()
            buildConfigField("boolean", "MB_PILOT", "true")
            buildConfigField("String", "MB_USER_AGENT", "\"" + agent.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
            // Real Media3 engine (DEC-RAES-015), debug only and opt-in; the simulated engine stays the default.
            val realPlayback = providers.environmentVariable("WAVE_REAL_PLAYBACK").orElse("").get() == "1"
            buildConfigField("boolean", "REAL_PLAYBACK", realPlayback.toString())
            // YouTube Music provider, anonymous path only (DEC-RAES-016/017): debug only and opt-in, false in release.
            val ytmPilot = providers.environmentVariable("WAVE_YTM_PILOT").orElse("").get() == "1"
            buildConfigField("boolean", "YTM_PILOT", ytmPilot.toString())
        }
    }
    sourceSets {
        // The exported schemas are an asset of the instrumented tests: `MigrationTestHelper` reads
        // the version being migrated *from* here, and without the directory it cannot open a past
        // version at all.
        getByName("androidTest").assets.srcDir("$projectDir/schemas")
    }
}

ksp {
    // Room exports the schema it compiles, version by version. Without it there is no artifact of
    // the past, and a migration can only be tested against a database built by today's entities —
    // which is exactly the hole the 5→6 test had to work around in words.
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(platform(libs.bom))
    implementation(libs.activity)
    implementation(libs.material)
    implementation(libs.icons)
    implementation(libs.navigation)
    implementation(libs.lifecycle)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.okhttp)
    implementation(libs.media3.hls)
    implementation(libs.media3.dash)
    implementation("com.github.teamnewpipe:NewPipeExtractor:v0.27.1")
    // YouTube stream resolution: live client catalog + cipher/EJS + PoToken route.
    implementation("com.github.MetrolistGroup.innertubex:innertubex-android:${libs.versions.innertubex.get()}")
    implementation(libs.ktor.core)
    implementation(libs.ktor.okhttp)
    implementation(libs.ktor.negotiation)
    implementation(libs.ktor.json)
    implementation(libs.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.serialization.json)
    implementation(libs.room.runtime)
    implementation(libs.work.runtime)
    ksp(libs.room.compiler)
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.10.0")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation(libs.junit)
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    androidTestImplementation(platform(libs.bom))
    androidTestImplementation(libs.room.testing)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
