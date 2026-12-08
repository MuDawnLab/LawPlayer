import java.util.Properties

plugins {
    id("com.android.application")
}

android {
    namespace = "com.lovemyshelf.noteplayer"
    compileSdk = 36

    val isPublic = (project.findProperty("isPublic")?.toString() ?: "false").toBoolean()
    val relPropFile = file(System.getProperty("user.home") + "/.android/lawplayer-release.properties")
    val relProps = Properties()
    val hasRelKey = if (isPublic && relPropFile.exists()) {
        relPropFile.inputStream().use { relProps.load(it) }
        val sf = relProps.getProperty("storeFile")?.trim().orEmpty()
        sf.isNotEmpty() && file(sf).exists()
    } else false

    defaultConfig {
        // 패키지 이름은 개인용(com.lovemyshelf.noteplayer)과 배포용(com.lovemyshelf.lawplayer)을 분리해 나란히 깔 수 있어요.
        applicationId = if (isPublic) "com.lovemyshelf.lawplayer" else "com.lovemyshelf.noteplayer"
        minSdk = 29
        targetSdk = 36
        versionCode = 35
        versionName = "35"
        buildConfigField("boolean", "IS_PUBLIC", isPublic.toString())
        manifestPlaceholders["appScheme"] = if (isPublic) "lawplayer" else "noteplayer"
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        // 로컬 디버그 서명 키(개발·개인 빌드용). 동일 키로 서명해야 덮어쓰기 설치가 가능합니다.
        create("pcDebugKey") {
            storeFile = file(System.getProperty("user.home") + "/.android/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        // 배포용 릴리즈 서명 키(~/.android/lawplayer-release.properties + .jks)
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
            // 배포용(isPublic=true)은 정식 릴리즈 키가 있으면 그것으로, 개인용(isPublic=false)은 기존 pcDebugKey로 서명해요.
            if (isPublic && hasRelKey) {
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

    packaging {
        resources {
            excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/DEPENDENCIES")
        }
    }
}

dependencies {
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // QR 코드 디코딩: ZXing core 3.5.4 (Apache License 2.0, 추가 전이 의존성 없음)
    // 출처: https://repo1.maven.org/maven2/com/google/zxing/core/3.5.4/core-3.5.4.pom
    implementation("com.google.zxing:core:3.5.4")
}
