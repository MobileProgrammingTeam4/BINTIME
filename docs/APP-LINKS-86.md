# #86 이메일 로그인 링크 App Links 자동 연결 (BT-013 후속)

담당 B. 협업 A/SM(Hosting 게시·release 서명), #138 2장이 이 결과를 재사용한다.

## 1. 원인 (2026-12-02 확인)

| 확인 | 결과 |
|---|---|
| 메일 링크 경로 `https://bintime-mobile.firebaseapp.com/__/auth/links` | 200. Firebase가 예약한 경로라 정상 응답 |
| `https://bintime-mobile.firebaseapp.com/.well-known/assetlinks.json` | **404 "Site Not Found"**. Hosting에 아무것도 게시된 적이 없음 |
| `https://bintime-mobile.web.app/.well-known/assetlinks.json` | 404, 위와 같음 |
| Manifest `EmailAuthActivity` | `autoVerify="true"`, `https` + `${authLinkHost}`(= `bintime-mobile.firebaseapp.com`) + `/__/auth/links`. 문서와 일치 |
| Firebase 콘솔 Android 앱 `com.team4.bintime` | SHA-1 4개·SHA-256 4개 등록(모두 debug). release 인증서 없음 |
| Firebase Auth SDK | BoM 35.1.0. Hosting 기반 이메일 링크 최소 요건(BoM 33.9.0+) 충족 |

Android는 `autoVerify` 도메인의 `/.well-known/assetlinks.json`을 받아 앱 서명 지문과 맞는지 확인한다. 파일이 없으니 확인이 실패하고(예전 AVD의 상태 `1024`), 링크가 브라우저로 열려 "Site Not Found"가 보였다.

공식 문서(Firebase App Links 안내)는 Hosting이 이 파일을 자동으로 만든다고 하지 않는다. 직접 만들어 Hosting에 게시해야 한다.
- https://firebase.google.com/support/guides/app-links-universal-links
- https://firebase.google.com/docs/auth/android/email-link-auth

## 2. 바꾼 것

| 파일 | 내용 |
|---|---|
| `hosting/.well-known/assetlinks.json` | 패키지 `com.team4.bintime`, 콘솔에 등록된 SHA-256 4개(대문자·콜론 형식) |
| `firebase.json` | `hosting.public = "hosting"`, assetlinks에 `Content-Type: application/json` 헤더. 기본 `ignore("**/.*")`를 쓰지 않는다(쓰면 `.well-known`이 빠짐) |
| `functions/test/appLinks.test.ts` | firebase.json·assetlinks·Manifest·패키지가 서로 맞는지 검사 |

- 앱 코드·Manifest는 바꾸지 않았다. 링크 경로 `/__/auth/links`는 Firebase 예약 경로라 Hosting 게시 뒤에도 그대로 Firebase가 응답한다.
- `hosting/` 폴더의 파일은 모두 공개 게시된다. 설명 문서·비밀값을 넣지 않는다.

## 3. 서명 지문 관리

SHA-256 지문은 인증서의 공개 값이라 저장소에 둬도 된다. **키스토어·암호·개인 키는 절대 공유·커밋하지 않는다.**

**추가** (새 팀원 debug, release 인증서)
1. 지문 확인: 저장소에서 `./gradlew signingReport` → 해당 Variant의 `SHA1`·`SHA-256`.
2. 관리자에게 두 값을 전달해 Firebase 콘솔 > 프로젝트 설정 > Android 앱 `com.team4.bintime`에 등록.
3. 같은 SHA-256을 `hosting/.well-known/assetlinks.json`에 추가하는 PR → 리뷰 → 관리자 승인 후 Hosting 게시.

**삭제**: 콘솔과 assetlinks 양쪽에서 지운다. 한쪽만 지우면 로그인(콘솔)과 링크 복귀(assetlinks) 중 하나만 동작한다.

**현재 목록**: 콘솔 SHA-256 4개를 그대로 옮겼다. 팀원은 5명이므로 각자 `signingReport`의 SHA-256이 목록에 있는지 확인하고, 없으면 위 절차로 추가한다.

**release 인증서**: 서명 방식(직접 서명 / 원스토어 관리 서명)이 정해지면 **실제 설치되는 앱의 인증서** SHA-256을 추가한다(#138 1·2장). 업로드 키만 넣고 끝내지 않는다. 출시본에 debug 지문을 남길지는 SM이 정한다. 남기면 그 debug 키가 있는 PC의 빌드도 로그인 링크를 받을 수 있다.

## 4. 게시 (관리자 승인 필요)

```bash
firebase deploy --only hosting --project bintime-mobile
```

- Hosting만 게시한다. Functions·Rules와 섞지 않는다.
- 게시 뒤 확인: `https://bintime-mobile.firebaseapp.com/.well-known/assetlinks.json`이 200·`application/json`이고 내용이 저장소와 같은지.
- 되돌리기: Firebase 콘솔 Hosting 릴리스 기록에서 이전 버전으로 롤백하거나 `firebase hosting:disable`(링크 자동 연결만 사라지고 `/__/auth/links`는 계속 동작).

## 5. 기기 검증 (게시 뒤)

```bash
adb shell pm verify-app-links --re-verify com.team4.bintime
adb shell pm get-app-links --user 0 com.team4.bintime
```

- `bintime-mobile.firebaseapp.com: verified`인지 기록한다. 사용자 선택(수동 연결)으로 된 결과와 구분한다.
- 수동 연결이 남은 기기는 먼저 `adb shell pm set-app-links-user-selection --user 0 --package com.team4.bintime false bintime-mobile.firebaseapp.com`로 지우고 다시 확인한다.
- 실제 국민대 메일의 로그인 링크를 같은 폰에서 눌러 브라우저 오류 없이 `EmailAuthActivity`로 돌아와 로그인되는지 확인한다. 만료·재사용·잘못된 링크는 기존 오류 흐름 그대로인지 본다.
- 이메일 주소·UID·전체 링크·oobCode는 로그와 스크린샷에서 지운다. 실제 메일 발송은 최소 횟수로 한다.

## 6. 검증 기록

| 항목 | 결과 |
|---|---|
| `npx vitest run --project unit test/appLinks.test.ts` | 4개 통과 |
| 로컬 Hosting 에뮬레이터(`firebase emulators:exec --project demo-bintime --only hosting`)로 `/.well-known/assetlinks.json` | 200, `application/json` |
| 운영 Hosting 게시·기기 `verified` 확인·실제 메일 링크 복귀 | **미실행**: 관리자 승인 후 게시 필요 |
