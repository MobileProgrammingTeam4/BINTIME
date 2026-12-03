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

// BT-053 release 서명(출시 키). 키스토어·비밀번호는 커밋하지 않는다(docs/BT-053.md 4장).
// local.properties 의 bintime.release.storeFile·storePassword·keyAlias·keyPassword 또는 -Pbintime.release.*=... 로만 넣는다.
// 값은 서명에만 쓰고 로그·BuildConfig·리소스에 넣지 않는다. 오류 메시지에는 빠진 키 이름만 적는다.
// 값이 없으면 debug·CI·동기화는 그대로이고, release 패키징 작업이 실제로 실행될 때만 멈춘다(서명 안 된 APK 방지).
val releaseSigningKeys = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
val releaseSigning: Map<String, String> = run {
    val local = Properties()
    val localFile = rootProject.file("local.properties")
    if (localFile.exists()) localFile.inputStream().use { local.load(it) }
    releaseSigningKeys.mapNotNull { key ->
        val name = "bintime.release.$key"
        val value = ((findProperty(name) as String?) ?: local.getProperty(name))?.trim()
        if (value.isNullOrEmpty()) null else key to value
    }.toMap()
}
val releaseSigningProblem: String? = run {
    val missing = releaseSigningKeys.filter { it !in releaseSigning }.map { "bintime.release.$it" }
    when {
        missing.isNotEmpty() -> "release 서명 값 없음: ${missing.joinToString()} (docs/BT-053.md 4장)"
        !rootProject.file(releaseSigning.getValue("storeFile")).isFile ->
            "release 서명 값 없음: bintime.release.storeFile 의 파일이 없음 (docs/BT-053.md 4장)"
        else -> null
    }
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
    signingConfigs {
        if (releaseSigningProblem == null) {
            create("release") {
                storeFile = rootProject.file(releaseSigning.getValue("storeFile"))
                storePassword = releaseSigning.getValue("storePassword")
                keyAlias = releaseSigning.getValue("keyAlias")
                keyPassword = releaseSigning.getValue("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            if (releaseSigningProblem == null) signingConfig = signingConfigs.getByName("release")
        }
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
// 서명 값이 없으면 release APK·AAB 를 만드는 작업이 실행될 때만 멈춘다(설정·debug 작업에는 영향 없음).
releaseSigningProblem?.let { problem ->
    tasks.matching { it.name in setOf("packageRelease", "packageReleaseBundle", "bundleRelease") }.configureEach {
        doFirst { throw GradleException(problem) }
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
