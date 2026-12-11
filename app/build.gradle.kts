plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    val releaseSigning = listOf(
        "CHATDECK_KEYSTORE", "CHATDECK_STORE_PASSWORD", "CHATDECK_KEY_ALIAS", "CHATDECK_KEY_PASSWORD"
    ).associateWith { providers.environmentVariable(it).orNull?.takeIf(String::isNotBlank) }
    check(releaseSigning.values.all { it == null } || releaseSigning.values.none { it == null }) {
        "Set all four ChatDeck release signing variables together."
    }
    val distributionKey = releaseSigning["CHATDECK_KEYSTORE"]?.let { path ->
        signingConfigs.create("distribution") {
            storeFile = file(path)
            storePassword = releaseSigning["CHATDECK_STORE_PASSWORD"]
            keyAlias = releaseSigning["CHATDECK_KEY_ALIAS"]
            keyPassword = releaseSigning["CHATDECK_KEY_PASSWORD"]
        }
    }

    namespace = "com.relaychat"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.relaychat"
        minSdk = 26
        targetSdk = 36
        versionCode = 24
        versionName = "1.9.1"
    }

    buildTypes {
        getByName("release") {
            signingConfig = distributionKey
        }
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.02.00"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-savedstate:2.8.7")
    implementation("androidx.datastore:datastore-preferences:1.1.2")
    implementation("androidx.room:room-runtime:2.7.1")
    implementation("androidx.room:room-ktx:2.7.1")
    implementation("androidx.work:work-runtime:2.10.1")
    ksp("androidx.room:room-compiler:2.7.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("net.sf.kxml:kxml2:2.3.0")
    implementation("io.noties.markwon:core:4.6.2")
    implementation("io.noties.markwon:ext-strikethrough:4.6.2")
    implementation("io.noties.markwon:ext-tables:4.6.2")
    implementation("io.noties.markwon:inline-parser:4.6.2")
    implementation("io.noties.markwon:ext-latex:4.6.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("org.json:json:20250107")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    testImplementation("org.xerial:sqlite-jdbc:3.41.2.2")
}
