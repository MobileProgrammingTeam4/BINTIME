import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.oss.licenses)
}

// google-services.json은 팀 정책상 Git에 올리지 않는다.
// 파일이 있는 로컬 환경에서만 Firebase 플러그인을 적용하고, 없으면(CI 등) Mock 모드로 빌드한다.
val googleServicesFile = file("google-services.json")
val firebaseProjectId: String? = if (googleServicesFile.exists()) {
    @Suppress("UNCHECKED_CAST")
    val json = groovy.json.JsonSlurper().parse(googleServicesFile) as Map<String, Any?>
    (json["project_info"] as? Map<String, Any?>)?.get("project_id") as? String
} else {
    null
}
if (googleServicesFile.exists()) {
    apply(plugin = "com.google.gms.google-services")
}

// #185 원스토어 심사용 예외 주소(정확한 주소 하나). 공개 저장소라 값은 커밋하지 않는다.
// local.properties 의 bintime.reviewTestEmail 또는 -Pbintime.reviewTestEmail=... 로만 넣고, 없으면 빈 값(예외 꺼짐).
// 심사용 APK 를 만들 때만 넣는다. 형식이 이상하면 빌드를 멈춘다(잘못된 값으로 조용히 꺼지지 않게).
val reviewTestEmail: String = run {
    val local = Properties()
    val localFile = rootProject.file("local.properties")
    if (localFile.exists()) localFile.inputStream().use { local.load(it) }
    val raw = (findProperty("bintime.reviewTestEmail") as String?) ?: local.getProperty("bintime.reviewTestEmail") ?: ""
    val value = raw.trim().lowercase()
    require(value.isEmpty() || Regex("^[a-z0-9._%+-]+@[a-z0-9-]+(\\.[a-z0-9-]+)+$").matches(value)) {
        "bintime.reviewTestEmail 형식이 올바르지 않습니다"
    }
    value
}

android { 
    namespace = "com.team4.bintime"
    compileSdk {
        version = release(37)
    }
    defaultConfig {
        applicationId = "com.team4.bintime"
        minSdk = 26
        targetSdk = 36
        // 원스토어 첫 출시(BT-053). 새로 올릴 때마다 versionCode 를 1씩 올린다.
        versionCode = 2
        versionName = "1.0.0"
        // 기기 테스트: 앱 시작 전에 Mock/로컬 에뮬레이터 모드를 고르는 runner(androidTest/BinTimeTestRunner).
        // 오케스트레이터로 테스트마다 새 프로세스를 띄우고 앱 데이터를 지운다. FirebaseApp.delete() 로 모드를 바꾸지 않는다.
        testInstrumentationRunner = "com.team4.bintime.BinTimeTestRunner"
        testInstrumentationRunnerArguments["clearPackageData"] = "true"
        // 이메일 링크가 돌아오는 Firebase Hosting 기본 도메인 (App Link intent-filter host)
        manifestPlaceholders["authLinkHost"] =
            if (firebaseProjectId != null) "$firebaseProjectId.firebaseapp.com" else "auth.invalid"
        buildConfigField("String", "REVIEW_TEST_EMAIL", "\"$reviewTestEmail\"")
    }
    buildFeatures {
        buildConfig = true
    }
    testOptions {
        execution = "ANDROIDX_TEST_ORCHESTRATOR"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-encoding", "UTF-8"))
}
dependencies {
    implementation(libs.appcompat)
    implementation(libs.material)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.firebase.storage)
    implementation(libs.firebase.database)
    implementation(libs.firebase.functions)
    implementation(libs.firebase.messaging)
    implementation(libs.firebase.appcheck)
    implementation(libs.oss.licenses)
    debugImplementation(libs.firebase.appcheck.debug)
    releaseImplementation(libs.firebase.appcheck.playintegrity)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    // 테스트 전용(앱 APK 에 포함되지 않음): 기기 테스트를 테스트마다 별도 프로세스로 실행
    androidTestUtil(libs.androidx.test.orchestrator)
    androidTestUtil(libs.androidx.test.services)
}
