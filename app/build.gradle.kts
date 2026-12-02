import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Podpisový klíč pro release: proměnné prostředí nebo ~/.gradle/gradle.properties
// KM_KEYSTORE (cesta k .jks), KM_KEYSTORE_PASSWORD, KM_KEY_ALIAS, KM_KEY_PASSWORD
fun secret(name: String): String? = (findProperty(name) as String?) ?: System.getenv(name)

android {
    namespace = "cz.kilometry"
    compileSdk = 35

    defaultConfig {
        applicationId = "cz.kilometry"
        minSdk = 26          // Android 8.0
        targetSdk = 35       // Android 15
        versionCode = 2
        versionName = "1.1.0"

        // Firemní přednastavení – zaměstnanec nic nenastavuje.
        // Přístup k odesílacímu e-mailu se doplní jako tajné hodnoty v GitHubu (KM_SMTP_*), nikdy ne do kódu.
        fun cfg(name: String, default: String) =
            buildConfigField("String", name, "\"" + (secret(name)?.takeIf { it.isNotBlank() } ?: default).replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
        cfg("KM_MAIL_TO", "vyskovepraceandel@gmail.com")
        cfg("KM_EMPLOYEE", "Jan Wáclav")
        cfg("KM_SMTP_HOST", "")
        cfg("KM_SMTP_PORT", "465")
        cfg("KM_SMTP_SECURITY", "SSL")
        cfg("KM_SMTP_USER", "")
        cfg("KM_SMTP_PASSWORD", "")
        cfg("KM_MAIL_FROM", "")
        // Zkušební odesílání bez hesla: přeposílací služba FormSubmit (příjemce jednou potvrdí odkaz v e-mailu)
        cfg("KM_RELAY_URL", "https://formsubmit.co/ajax/vyskovepraceandel@gmail.com")
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        create("release") {
            // 1) klíč z tajných hodnot (KM_KEYSTORE…), jinak 2) firemní klíč v soukromém repozitáři (signing/)
            val ks = secret("KM_KEYSTORE")?.takeIf { it.isNotBlank() }
            val repoKs = rootProject.file("signing/release.jks")
            val repoProps = rootProject.file("signing/signing.properties")
            if (ks != null && file(ks).exists()) {
                storeFile = file(ks)
                storePassword = secret("KM_KEYSTORE_PASSWORD")
                keyAlias = secret("KM_KEY_ALIAS")
                keyPassword = secret("KM_KEY_PASSWORD")
            } else if (repoKs.exists() && repoProps.exists()) {
                val pr = Properties().apply { repoProps.inputStream().use { load(it) } }
                storeFile = repoKs
                storePassword = pr.getProperty("KM_KEYSTORE_PASSWORD")
                keyAlias = pr.getProperty("KM_KEY_ALIAS")
                keyPassword = pr.getProperty("KM_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            val rel = signingConfigs.getByName("release")
            // bez vlastního klíče se release podepíše ladicím klíčem (instalovatelné, ale aktualizace
            // pak musí být podepsány stejným ladicím klíčem – pro firemní nasazení použijte vlastní klíč)
            signingConfig = if (rel.storeFile != null) rel else signingConfigs.getByName("debug")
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
        abortOnError = false   // zpráva lint se vytvoří vždy; závažné (fatal) chyby zastaví release build
        checkReleaseBuilds = true
        // aplikace je záměrně jen česká a bez knihoven AndroidX
        disable += setOf("MissingTranslation", "SetTextI18n", "HardcodedText", "ObsoleteSdkInt", "GradleDependency", "OldTargetApi")
    }
    packaging {
        resources.excludes += setOf("DebugProbesKt.bin")
    }
}

dependencies {
    // Aplikace nemá žádné běhové závislosti kromě standardní knihovny Kotlin.
    testImplementation("junit:junit:4.13.2")
}
