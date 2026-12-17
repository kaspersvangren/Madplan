plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dk.kasvan.afgang"
    compileSdk = 35

    defaultConfig {
        applicationId = "dk.kasvan.afgang"
        minSdk = 26
        targetSdk = 34
        versionCode = (System.getenv("VERSION_CODE") ?: "1").toInt()
        versionName = System.getenv("VERSION_NAME") ?: "1.0.0-lokal"
    }

    // Fast nøgle, så nye versioner kan installeres oven på de gamle.
    // Den ligger i repoet: det er en hobby-app, og opdateringer hentes kun fra din egen udgivelse.
    signingConfigs {
        create("fast") {
            storeFile = file("../signering/afgang.p12")
            storeType = "PKCS12"
            storePassword = System.getenv("KEYSTORE_PASSWORD") ?: "afgang-rejse-2026"
            keyAlias = "afgang"
            keyPassword = System.getenv("KEYSTORE_PASSWORD") ?: "afgang-rejse-2026"
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("fast")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    // Ingen biblioteker i selve app'en — kun JUnit til prøverne, der kører før hver udgivelse
    testImplementation("junit:junit:4.13.2")
}
