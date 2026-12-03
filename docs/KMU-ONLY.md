# 국민대학교 학생만 이용 (학교 이메일 @kookmin.ac.kr 한정)

- 결정: 2026-12-02 SM(A) 동의. 담당 B. 시연 이후 적용.
- 범위: 학교 이메일 검사 네 곳을 `@kookmin.ac.kr`로 맞추고, 프로필 학과 검색 목록을 국민대 공식 목록으로 바꾼다.
- 바꾸지 않는 것: 인증 방식(이메일 링크), 프로필 저장 형식, 기존 데이터. 데이터 이전·삭제는 없다.

## 1. 허용 기준

- `@kookmin.ac.kr`과 **정확히 같은 도메인만** 허용한다. 대소문자와 앞뒤 공백은 무시한다.
- 하위 도메인(`@cs.kookmin.ac.kr`), 다른 학교(`@snu.ac.kr`, `@mit.edu`), 비슷한 도메인(`@evilkookmin.ac.kr`, `@kookmin.ac.kr.evil.com`)은 거부한다.
- 서버와 Rules는 여기에 더해 **이메일 인증(`email_verified == true`)** 이 된 계정만 받는다.

| 위치 | 검사 | 바꾼 값 |
|---|---|---|
| 앱 이메일 입력·링크 확인 | `auth/EmailVerificationState.java` | `^[a-zA-Z0-9._%+-]+@kookmin\.ac\.kr$` |
| 서버 Callable 전체 | `functions/src/ai/emailPolicy.ts` + `ALLOWED_EMAIL_SUFFIXES` | `kookmin.ac.kr` |
| Firestore Rules `isSchoolUser()` | `firestore.rules` | `^[a-z0-9._%+-]+@kookmin[.]ac[.]kr$` |
| Storage Rules `isSchoolUser()` | `storage.rules` | 위와 같음 |

`functions/test/schoolEmailRulesParity.test.ts`가 네 곳이 같은 도메인인지, Rules 정규식과 서버가 같은 판단을 하는지 확인한다.

### 서버 설정 형식 (`ALLOWED_EMAIL_SUFFIXES`)

예전 서버는 모든 항목 앞에 점을 붙여 "도메인 끝이 접미사와 같고 그 앞에 글자가 더 있어야" 통과시켰다. 그래서 `.kookmin.ac.kr`로 바꾸면 정작 `@kookmin.ac.kr`이 거부된다. 이번에 항목 형식을 두 가지로 나눴다.

| 항목 | 뜻 | 예 |
|---|---|---|
| 점 없음 `kookmin.ac.kr` | 도메인이 **정확히 같을 때만** | `@kookmin.ac.kr` 허용, `@cs.kookmin.ac.kr`·`@evilkookmin.ac.kr` 거부 |
| 점으로 시작 `.ac.kr` | 그 **하위 도메인만** (예전 방식) | `@x.ac.kr` 허용, `@ac.kr`·`@evilac.kr` 거부 |

- 쉼표로 여러 개를 적을 수 있다. 형식이 잘못된 항목은 버리고, 남는 항목이 없으면 모든 Callable을 거부한다.
- 운영·에뮬레이터·예시 값은 모두 `ALLOWED_EMAIL_SUFFIXES=kookmin.ac.kr`이다(`functions/.env.bintime-mobile`, `.env.demo-bintime`, `.env.example`).

## 2. 한계

- **Firebase Auth의 로그인 계정 생성 자체는 막지 못한다.** 앱을 거치지 않고 다른 학교 메일로 이메일 링크 로그인을 하면 Auth 계정은 생긴다. 하지만 서버 Callable과 Firestore·Storage Rules가 모두 거부해서 프로필·검색·요청·채팅을 쓸 수 없다.
- 계정 생성까지 막으려면 Identity Platform 업그레이드와 차단 함수(beforeCreate)가 필요하다. 이번 범위에서는 하지 않는다.
- 예전 APK는 앱 화면에서 다른 학교 메일을 받아 주지만, 서버와 Rules에서 거부되므로 데이터 접근은 막힌다.

## 3. 기존 운영 계정 확인

게시 전에 운영 `bintime-mobile`의 계정을 이메일 도메인별 **건수만** 셌다(2026-12-02, SM 승인, 읽기 전용, 이메일·UID 원문 미출력·미저장).

| 대상 | 전체 | `@kookmin.ac.kr` | 국민대 하위 도메인 | 그 밖 | 이메일 없음 |
|---|---:|---:|---:|---:|---:|
| Firestore `users` | 7 | 7 | 0 | 0 | 0 |
| Firebase Auth 계정 | 7 | 7 | 0 | 0 | 0 |

국민대만 허용해도 막히는 기존 계정이 없어 따로 처리할 계정은 없다. 게시 직전에 계정이 늘었다면 같은 방법으로 다시 센다.

## 4. 학과 검색 목록

- 프로필 등록·수정의 학과 검색(`profile/KookminDepartments.java`, 예전 이름 `MockDepartmentRepository`)을 국민대 공식 목록으로 바꿨다.
- 출처: 국민대학교 홈페이지 「대학조직」 https://www.kookmin.ac.kr/user/unIntr/unSttu/univOrgn/index.do (확인 2026-12-02). 같은 사이트의 「대학 안내」 페이지와 대조했고, 신설 학부까지 적힌 「대학조직」을 기준으로 삼았다.
- 단과대학 15곳의 학부·학과 59개를 넣었다. 프로필에는 학부·학과 이름을 저장하고, 전공은 목록의 보조 문구와 검색에만 쓴다(예: "피아노"로 검색하면 음악학부).
- 뺀 것: 교양대학 교과·영역, 교직과정부(학과가 아님), 센터·시설(공학교육혁신센터, 학술림관리소, 공연장, 전공상담센터), 대학원.
- 표기는 페이지 그대로 쓴다. 「자동차모빌리티대학【전공자율선택】」만 괄호를 빼고 「자동차모빌리티대학 전공자율선택」으로 적었다.
- **기존 계정의 학과 값은 그대로 둔다.** Rules는 학과가 목록에 있는지 검사하지 않으므로(1~50자 문자열) 예전 목록의 학과도 계속 저장·표시된다. 사용자가 프로필을 수정하면서 학과를 다시 고르면 새 목록 값으로 바뀐다.
- 학과가 바뀌면 위 페이지를 다시 확인해 목록과 `VERIFIED_AT`을 고친다.

## 5. 게시 순서 (관리자 승인 후)

1. PR을 `develop`에 병합한다.
2. Functions와 Rules를 같은 날 함께 게시한다. #169 프로필 필드 규칙도 이때 함께 올라간다.
   - `firebase deploy --only functions,firestore:rules,storage --project bintime-mobile`
   - Functions 게시가 `.env.bintime-mobile`의 `ALLOWED_EMAIL_SUFFIXES=kookmin.ac.kr`을 함께 올린다.
3. 새 APK를 빌드해 배포한다(앱 화면 검사·안내 문구·학과 목록).
4. 게시 뒤 확인: 국민대 계정으로 로그인·검색·프로필 사진 보기가 되는지, 다른 학교 계정으로 Callable이 `PERMISSION_DENIED`인지.

## 7. 원스토어 심사용 계정 예외 (#185)

심사자는 국민대 메일이 없어 로그인할 수 없다. 그래서 **팀이 관리하는 심사 전용 메일 주소 하나만** 예외로 허용한다(SM 승인, #185). 도메인 단위 허용은 없고, `email_verified` 조건은 그대로다.

**주소는 저장소·이슈·PR에 적지 않는다.** 실제 주소와 메일 계정 접속 정보는 원스토어 「검증 시 참고사항」(비공개 칸)과 배포 담당의 로컬 설정에만 둔다.

| 위치 | 방식 | 커밋 값 | 담당 |
|---|---|---|---|
| 서버 Callable | `functions/src/ai/emailPolicy.ts` `ALLOWED_TEST_EMAILS`: 주소 전체가 정확히 같을 때만 통과 | `.env.*` 빈 값 | E (#187) |
| Firestore·Storage Rules | `isSchoolUser()` 안 `isReviewer()`: 커스텀 클레임 `bintimeReviewer`가 지금 토큰 이메일(소문자)과 같을 때만 통과 | 주소 없음(클레임은 관리자 스크립트로만) | B |
| 앱 이메일 검사 | `EmailVerificationState.isValidUniversityEmail`: `BuildConfig.REVIEW_TEST_EMAIL`과 정확히 같을 때도 통과 | 빈 값(`local.properties`의 `bintime.reviewTestEmail` 또는 `-Pbintime.reviewTestEmail`로만 넣음) | B |

- 별칭(`+1`), 같은 도메인의 다른 주소, 하위 도메인은 세 곳 모두 거부한다.
- Rules는 클레임을 지금 이메일과 비교하므로, 계정 이메일이 바뀌면 자동으로 막힌다. 클레임이 문자열이 아니면 거부한다.
- 앱 빌드 값은 형식이 이상하면 빌드를 멈춘다(조용히 꺼지지 않게).
- 커밋 값이 비어 있는지는 `functions/test/schoolEmailRulesParity.test.ts`가 검사한다(`.env.*`의 `ALLOWED_TEST_EMAILS`, `app/build.gradle.kts`에 주소 없음, 두 Rules의 `isReviewer()` 동일).

**`ALLOWED_TEST_EMAILS`를 읽는 배포 함수 (21개)**: 환경 변수는 함수마다 배포할 때 들어가므로, 켜고 끌 때 아래 함수를 모두 다시 배포한다. 공통 검사(`checkSchoolEmail`)를 부르는 파일 수(11개)와 배포 함수 수는 다르다(한 파일이 여러 함수를 만든다).

| 영역 | 함수 |
|---|---|
| AI (E) | `aiPing`, `analyzeTimetable`, `generateProfile`, `recommendPlace`, `suggestChatReplies` |
| 매칭 (A) | `searchMatches` |
| 요청·매칭 (D) | `createMatchRequest`, `cancelMatchRequest`, `respondToMatchRequest`, `endMatch` |
| 알림 (D) | `registerNotificationDevice`, `updateNotificationSettings`, `requestPopupPolicy` |
| 채팅 (E) | `ensureMatchChat`, `leaveChatRoom` |
| 후기 (E) | `submitReview`, `getMatchReview` |
| 차단·신고·탈퇴 (B) | `blockUser`, `unblockUser`, `submitReport`, `deleteAccount` |

```bash
firebase deploy --project bintime-mobile --only functions:aiPing,functions:analyzeTimetable,functions:generateProfile,functions:recommendPlace,functions:suggestChatReplies,functions:searchMatches,functions:createMatchRequest,functions:cancelMatchRequest,functions:respondToMatchRequest,functions:endMatch,functions:registerNotificationDevice,functions:updateNotificationSettings,functions:requestPopupPolicy,functions:ensureMatchChat,functions:leaveChatRoom,functions:submitReview,functions:getMatchReview,functions:blockUser,functions:unblockUser,functions:submitReport,functions:deleteAccount
```

배포 전에 `grep -rl checkSchoolEmail functions/src`와 `functions/src/index.ts`로 목록이 그대로인지 다시 확인하고, 배포 뒤 `firebase functions:list --project bintime-mobile`로 21개가 모두 새로 배포됐는지 본다. 새 Callable이 공통 검사를 쓰게 되면 이 표에 더한다.

**켜는 순서** (Rules·Functions 배포·클레임 부여는 관리자 승인)
1. Rules(이 변경)·Functions(#187)를 develop 일괄 배포에 포함한다. 이때는 값이 비어 있어 동작 변화가 없다.
2. 배포 담당(E)이 로컬 `.env.bintime-mobile`에 `ALLOWED_TEST_EMAILS=<심사 주소>`를 넣고 위 21개 함수를 배포한다.
3. **배포 직후 `.env.bintime-mobile`의 `ALLOWED_TEST_EMAILS`를 빈 값으로 되돌리고, `git diff`·`git status`로 주소가 남지 않았는지 확인한다(커밋 금지).** 이 파일은 커밋되는 파일이라, 잊으면 push 뒤에야 parity 테스트가 잡는다. 배포된 함수에는 값이 그대로 남는다.
4. 심사용 APK: `local.properties`에 `bintime.reviewTestEmail=<심사 주소>`를 넣고 release를 빌드한다. 빌드 뒤 값을 지운다.
5. 팀이 심사용 APK로 그 주소로 **한 번 로그인만** 해서 Auth 계정을 만든다. 클레임 전에는 공개 프로필·사진 읽기(`isSchoolUser()`)가 거부되므로 프로필·시간표 준비는 7번에서 한다.
6. 클레임 도구 `functions/scripts/reviewer-claim.mjs --grant`(#194, 사용법은 파일 머리 주석)로 그 계정에만 클레임 `bintimeReviewer=<심사 주소 소문자>`를 붙인다. 셸 `ALLOWED_TEST_EMAILS`에 2번과 같은 값이 있어야 하고, 계정이 없으면 `USER_NOT_FOUND`, 이메일 인증 전이면 `NOT_VERIFIED`. 실행 뒤 셸 기록의 주소를 지운다.
7. 앱에서 로그아웃 뒤 다시 로그인해 새 토큰에 클레임을 받는다(그대로 두면 최대 1시간 뒤 반영). 그다음 프로필·시간표를 만들고, 심사자가 바로 기능을 볼 수 있게 데모 상대 계정과 매칭도 준비한다.
8. 확인: AI 호출(서버 판정)과 상대 프로필·사진 보기(Rules 판정)가 되는지, 국민대 계정이 그대로 되는지 본다.

**끄는 순서** (업데이트 심사 때마다 다시 필요하면 켜는 순서를 반복한다)
1. 심사 계정을 더 쓰지 않으면 **먼저 앱에서 탈퇴**한다. `deleteAccount`도 학교 이메일 검사를 하므로 예외를 끈 뒤에는 앱에서 탈퇴할 수 없다(그때는 관리자 승인 뒤 콘솔에서 지워야 하고, 탈퇴 처리처럼 데이터가 정리되지 않는다). 다음 심사에 다시 쓸 계정이면 남겨 둔다.
2. `reviewer-claim.mjs --revoke`로 클레임을 떼고 refresh token을 취소한다. 이미 받은 ID 토큰은 Rules에서 최대 1시간 유효하다. revoke는 클레임이 없어도 토큰을 취소하므로, **실행 전 `--email` 주소가 심사 주소인지 다시 확인한다**(틀리면 다른 계정이 로그아웃된다).
3. `ALLOWED_TEST_EMAILS`를 비운 채 위 21개 함수를 다시 배포하고 `functions:list`로 확인한다.
4. 다음 앱 업데이트는 `bintime.reviewTestEmail` 없이 빌드한다.
5. 확인: 1시간 뒤(또는 재로그인 뒤) 같은 계정의 AI 호출·상대 프로필 읽기가 거부되는지 본다(계정을 남긴 경우).

**알려진 점**: 심사용 APK에는 그 주소 문자열이 들어간다(비밀번호는 아님). 승인된 APK가 그대로 배포되므로 다음 업데이트에서 값을 빼는 것을 잊지 않는다.

## 8. 검증

- Functions 단위 테스트: `npm --prefix functions test` (서버 도메인 판단, 네 곳 일치)
- 에뮬레이터 테스트: `firebase emulators:exec --project demo-bintime --only auth,firestore,database,storage "npm --prefix functions run test:emulator"` (Rules: 국민대 허용, 하위 도메인·다른 학교 거부)
- Android: `./gradlew testDebugUnitTest` (`MockAuthRepositoryTest.universityEmailDomainValidation`, `KookminDepartmentsTest`)
- 테스트 계정 주소는 모두 `@kookmin.ac.kr`로 바꿨다. 에뮬레이터 기기 테스트용 계정도 `bt040-qa@kookmin.ac.kr`이다(`docs/DEVICE-TESTS.md`).
