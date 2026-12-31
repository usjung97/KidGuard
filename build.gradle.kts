// 플러그인은 여기서 한 번만 불러오고(apply false), 각 모듈은 버전 없이 적용한다.
// 두 Android 앱(app, parent)이 같은 AGP를 공유해야 하기 때문이다.
// AGP는 Google Maven(dl.google.com)에서 받으므로, :core 만 빌드할 때도 그 주소에 접속할 수 있어야 한다.
plugins {
    id("com.android.application") version "8.13.0" apply false
    id("com.android.library") version "8.13.0" apply false
    id("org.jetbrains.kotlin.android") version "2.2.20" apply false
    id("org.jetbrains.kotlin.jvm") version "2.2.20" apply false
}
