plugins {
    id("com.android.application")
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
    compileSdk = 37

    defaultConfig {
        applicationId = "com.relaychat"
        minSdk = 26
        targetSdk = 37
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

    testOptions.unitTests.isIncludeAndroidResources = true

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
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-savedstate:2.11.1")
    implementation("androidx.datastore:datastore-preferences:1.3.0")
    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.work:work-runtime:2.12.0")
    ksp("androidx.room:room-compiler:2.8.5")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0") {
        // We reject encrypted PDFs and never use PDFBox's certificate decryption handler.
        exclude(group = "org.bouncycastle", module = "bcpkix-jdk15to18")
    }
    constraints {
        implementation("org.bouncycastle:bcprov-jdk15to18:1.87")
        implementation("org.bouncycastle:bcutil-jdk15to18:1.87")
    }
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("net.sf.kxml:kxml2:2.3.0")
    implementation("io.noties.markwon:core:4.6.2")
    implementation("io.noties.markwon:ext-strikethrough:4.6.2")
    implementation("io.noties.markwon:ext-tables:4.6.2")
    implementation("io.noties.markwon:inline-parser:4.6.2")
    implementation("io.noties.markwon:ext-latex:4.6.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("org.json:json:20260814")
    testImplementation("com.squareup.okhttp3:mockwebserver:5.5.1")
    testImplementation("com.squareup.okhttp3:okhttp-tls:5.5.1")
    testImplementation("org.xerial:sqlite-jdbc:3.55.0.0")
}
