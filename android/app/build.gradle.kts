import java.util.Properties

plugins {
    id("com.android.application")
}

android {
    namespace = "com.lovemyshelf.lawplayer"
    compileSdk = 36

    // 정식 서명 키 설정(~/.android/lawplayer-release.properties와 그 안에 적은 키 파일)이 있으면 그 키로 서명합니다.
    val relPropFile = file(System.getProperty("user.home") + "/.android/lawplayer-release.properties")
    val relProps = Properties()
    val hasRelKey = if (relPropFile.exists()) {
        relPropFile.inputStream().use { relProps.load(it) }
        val sf = relProps.getProperty("storeFile")?.trim().orEmpty()
        sf.isNotEmpty() && file(sf).exists()
    } else false

    defaultConfig {
        applicationId = "com.lovemyshelf.lawplayer"
        minSdk = 29
        targetSdk = 36
        versionCode = 200
        versionName = "2.0.0"

        manifestPlaceholders["appLabel"] = "Law Player"
        manifestPlaceholders["appScheme"] = "lawplayer"
        manifestPlaceholders["appIcon"] = "ic_launcher"

        buildConfigField("boolean", "IS_PUBLIC", "true")
        buildConfigField("String", "APP_SCHEME", "\"lawplayer\"")
        buildConfigField("String", "APP_NAME_HINT", "\"LawPlayer\"")
        buildConfigField("String", "BACKUP_DIR_NAME", "\"LawPlayer 원본\"")
        buildConfigField("String", "PAPER_REL_DIR", "\"Law Player/종이 묶음/\"")
        buildConfigField("String", "XFER_FILE_PREFIX", "\"LawPlayer 자료 태블릿\"")
        buildConfigField("String", "KEYSTORE_ALIAS", "\"lawplayer-keys\"")
        buildConfigField("String", "WAKELOCK_TAG", "\"LawPlayer:ai\"")
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        // Android SDK가 만드는 디버그 서명 키
        create("pcDebugKey") {
            storeFile = file(System.getProperty("user.home") + "/.android/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (hasRelKey) {
            create("lawplayerRelease") {
                storeFile = file(relProps.getProperty("storeFile").trim())
                storePassword = relProps.getProperty("storePassword").trim()
                keyAlias = relProps.getProperty("keyAlias").trim()
                keyPassword = relProps.getProperty("keyPassword").trim()
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // 정식 키가 없으면 디버그 키로, 디버그 키도 없으면 서명하지 않은 APK를 만듭니다.
            if (hasRelKey) {
                signingConfig = signingConfigs.getByName("lawplayerRelease")
            } else if (signingConfigs.getByName("pcDebugKey").storeFile?.exists() == true) {
                signingConfig = signingConfigs.getByName("pcDebugKey")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    androidResources {
        // 글꼴은 압축하지 않고 넣어서 앱이 파일을 그대로 메모리에 비춰 씀(통째로 읽어 들이지 않아 메모리를 덜 씀)
        noCompress += listOf("ttf", "otf")
    }

    packaging {
        resources {
            excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/DEPENDENCIES")
        }
    }
}

dependencies {
    // PDF 파싱 및 주석 읽기: PdfBox-Android 2.0.27.0 (Apache License 2.0)
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // QR 코드 디코딩: ZXing core 3.5.4 (Apache License 2.0)
    implementation("com.google.zxing:core:3.5.4")
}
