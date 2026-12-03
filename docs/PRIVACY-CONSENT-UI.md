# 이메일 인증 전 고지·동의 UI 인수인계 (#190)

## 화면과 동작

- 이메일 입력 → 발송 버튼 → 필수 동의 바텀시트 → 동의하고 링크 발송 → 인증 → 기존 메인/신규 시간표·프로필. 기존 회원도 발송 전 동의받는 것은 사용자 결정이다.
- 만 18세 이상 국민대 재학생 확인, 이용약관, 개인정보 수집·이용은 기본 미선택. 모두 동의는 맨 아래이며 전체 선택·해제·부분 선택을 반영한다.
- 시트 배경·핸들·타이포는 공통 `sheet_match_selection`을 재사용한다. 내용 높이, 최대 화면 85%, 긴 내용 스크롤. 닫기 버튼 없이 드래그·뒤로·바깥 터치로 닫으면 발송하지 않는다.
- 항목 자체 start padding 20dp, 행 좌우 12dp, 최소 높이 48dp, 전체 동의 위 8dp, 주요 버튼 위 16dp.
- #186 `docs/SIGNUP-CONSENT.md`의 문구와 AI 국외 처리 안내를 반영했다. 최신 사용자 결정에 따라 별도 고지 요약과 기기 저장 안내 문구는 화면에서 생략하고, 고지는 `>`의 전체 처리방침에서 확인한다. 기기 저장 동작은 유지한다. 최신 사용자 결정인 모두 동의 하단 배치와 발송 전 전체 회원 동의가 #186 초안의 배치/신규 회원 설명보다 우선한다.
- 전문 보기는 #191 `LegalPages.open`을 재사용해 `https://bintime-mobile.web.app/privacy`, `/terms`를 연다. 전문을 열어도 체크하지 않는다. 목업 상세 시트와 문구는 제거했다.
- `LegalPages.java`와 `strings_profile.xml`의 legal_* 항목은 #191 원본을 그대로 선반영했다. 마이페이지 메뉴 변경은 가져오지 않았다. #191 병합 때 동일 구현을 유지하고 중복 클래스를 만들지 않는다.

## 동의 내역과 링크 복귀

- `ConsentRecordStore`의 설치 내 로컬 설정 `signupConsent`에 정규화한 이메일의 SHA-256, termsVersion, privacyVersion, acceptedAt(기기 시각), adultStudent를 저장한다. 해시는 익명정보가 아니며 원문 이메일의 추가 사본을 줄이는 용도다.
- 현재 내부 문구 버전은 `signup-2026-12-03`. #186 고지 내용이 바뀌면 버전과 화면을 함께 검토한다. 기기 시각은 서버 증빙으로 취급하지 않는다.
- 필수 동의 확인 결과의 대상 이메일·인증 상태가 현재와 같을 때만 저장 후 발송한다. 저장 실패 시 발송하지 않고 재시도를 안내한다.
- 새 로그인은 저장 내역만으로 동의를 생략하지 않는다. 이메일 변경 시 현재 UI 확인을 해제한다.
- 같은 기기의 링크 복귀는 AuthRepository의 발송 성공 후 저장된 pendingEmail과 일치하는 현 버전 동의 기록이 있을 때 새 Activity/프로세스에서도 바로 인증한다. pendingEmail만 있거나, 다른 이메일·버전·동의 기록 없음이면 이메일 확인/동의 후 진행한다. 과거 버전 발송을 동의 완료로 소급하지 않는다.
- 서버로 동의 기록을 보내지 않는다. `backup_rules.xml`, `data_extraction_rules.xml`로 클라우드 백업과 기기 이전에서 동의 설정을 제외한다. Mock 기록은 별도 `signupConsentMock`이며 운영 기록을 건드리지 않는다.

## 알림

- 최초 메인/알림 설정의 OS 요청 전에 공통 ConfirmDialog로 선택 권한·목적·거부해도 이용 가능함을 알린다. 알림 허용만 OS 요청, 나중에·뒤로·바깥 터치는 요청 없이 닫는다.
- 설치 단위 explained와 실제 OS 요청 asked를 분리한다. 이후에는 반복 안내하지 않고 알림 설정 하단의 기기 설정 링크로 허용/철회한다. 계정별 알림 설정·광고 수신동의와 별개다.

## 의존성과 범위

- #186은 develop `c1dca78`에 병합됐으며 #190에도 충돌 없이 반영했다. `SIGNUP-CONSENT.md` 3장의 고지는 전문에서 확인하도록 최신 UI 결정을 문서에 동기화했다. #191(공통 링크)은 확인 시 아직 미병합이다.
- 2026-12-03 병합 후 공개 `/privacy`, `/terms`를 다시 GET했으며 둘 다 HTTP 404였다. 저장소 코드 병합과 Hosting 게시는 별개다. 실제 페이지 게시는 B·SM 담당이며 이 작업에서는 배포하지 않는다.
- 새 서버 컬렉션/API/Rules 변경 없음. 최종 법적 검토·국외 이전 처리 근거 확정·실제 이메일/운영 OS 허용 E2E는 별도이며 이 PR만으로 심사 준비 완료로 보지 않는다.
- 사진 사전 팝업·광고 수신 동의·테스트 메일 정책은 추가하지 않는다.

## 검증

- `gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest --tests 'com.team4.bintime.auth.*' :app:lintDebug`
- Pixel 10 Mock `PrivacyConsentDeviceTest`: 발송 전 미동의·닫기 미발송·전체/부분 선택·회전·대상 변경·확인 후 발송, Bundle 없는 새 Activity의 링크 자동 인증과 이메일 기록 불일치 검증.
- [시트 화면](./images/privacy-consent/consent-sheet.png)은 리뷰 반영 후 Pixel 10 Mock 증거다. 별도 고지 요약과 기기 저장 문구를 제거하고 전문 링크·국외 처리 안내를 유지한다.
- 리뷰 수정 검증: Android 빌드·lint·인증 JVM 39건, Pixel 10 Mock 회귀 4건 통과. 새 Activity 링크 자동 인증과 대기 이메일/기록 불일치 시 동의 재요청을 확인했다. OS가 프로세스를 실제로 종료한 상황·실제 이메일·공개 페이지 본문은 검증하지 않았다.
- #186 병합 후 추가 검증: Android debug·계측 APK 빌드/lint, Pixel 10 Mock 5건, `functions/test/legalPages.test.ts` 9건 통과. 전문 보기의 HTTPS 브라우저 액션은 instrumentation monitor로 가로채 운영 네트워크 없이 확인했고, 열람 시 미체크 상태를 유지한다. 실제 공개 페이지는 별도 GET으로 404를 확인했으므로 정상 열람 완료로 보고하지 않는다.
- 실제 실행 결과와 미실행 항목은 완료 보고에 구분한다. 운영 Firebase·실제 메일·FCM·배포는 수행하지 않는다.
