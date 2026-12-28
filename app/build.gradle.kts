plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 버전 번호: GitHub Actions 실행 번호를 그대로 씀 (빌드할 때마다 1씩 올라가 덮어 설치 가능)
val runNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

// 서명 키: GitHub Actions가 비밀값(RADIO_KEYSTORE_B64)을 파일로 풀어 경로를 넘겨 줌
// 같은 키로 서명해야 휴대폰에서 지우지 않고 덮어 설치할 수 있음
val keystorePath: String? = System.getenv("RADIO_KEYSTORE")
val keystorePassword: String? = System.getenv("RADIO_KEYSTORE_PASSWORD")

android {
    namespace = "io.github.nemo4.radio"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.nemo4.radio"
        minSdk = 26
        targetSdk = 35
        versionCode = runNumber
        versionName = "1.0.$runNumber"
    }

    signingConfigs {
        create("release") {
            if (keystorePath != null) {
                storeFile = file(keystorePath)
                storeType = "pkcs12"
                storePassword = keystorePassword
                keyAlias = "radio"
                keyPassword = keystorePassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // 서명 키가 없으면(로컬 시험 빌드) 디버그 키로 서명
            signingConfig = if (keystorePath != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        // 앱 안 업데이트 확인에서 지금 버전 번호(BuildConfig.VERSION_CODE)를 씀
        buildConfig = true
    }
    lint {
        // 빌드 시간을 줄이기 위해 릴리스 빌드 때 lint 검사 생략
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    // 캐스트 버튼(MediaRouteButton)이 AppCompat 화면을 필요로 함
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.mediarouter:mediarouter:1.7.0")
    // Media3: ExoPlayer(HLS 재생) + MediaSessionService(알림창 재생 바·백그라운드 재생)
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
    // 구글 홈·크롬캐스트로 보내기 (Media3 CastPlayer + Google Cast SDK, 기본 미디어 수신기 사용)
    implementation("androidx.media3:media3-cast:1.5.1")
    implementation("com.google.android.gms:play-services-cast-framework:21.5.0")
    implementation("com.google.guava:guava:33.3.1-android")
}
