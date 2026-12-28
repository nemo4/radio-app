// 플러그인 버전은 여기서만 정함 (빌드는 GitHub Actions에서 Gradle 8.11.1 + JDK 17로 실행)
plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
}
