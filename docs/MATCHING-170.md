# Issue #170 — 확정 약속을 제외한 남은 공강 검색과 시간표 표시

이 작업은 A·C·D 범위를 나누지 않는 사용자 승인 통합 후속이다. 최초 기준 develop `bcab600`, 리뷰 보완 시 최신 develop `bb2d3fc` 통합.
관련 #17·18·19·31·38·47·56·58, PR #161·165. 기존 문서의 ‘기준 공강 하나’ 정책을 아래처럼 구체화한다.

## 확정 정책

- 선택한 주간 공강 원본은 유지한다. 검색 시 실제 날짜의 ACTIVE 약속 구간만 빼서 남은 구간을 만든다.
- 양쪽 사용자 모두 적용한다. ENDED·다른 날짜는 점유하지 않는다. 인접 구간은 `[start,end)`로 충돌하지 않는다.
- 지금 남은 시간 우선, 없으면 기존 오늘~7일 후 범위의 가장 가까운 구간. 최소 길이보다 짧으면 다른 블록/날짜로 넘어간다.
- 내 유효 기준 구간을 정한 뒤 후보가 없으면 결과 없음. 후보 부재만으로 다른 구간을 자동 탐색하지 않는다.
- 13~17 공강·14~15 ACTIVE에서 최소 60 → 13~14, 90/120 → 15~17, 150/180 → 다른 적합 블록(현재 13시 이전 예).
- 시간표·freeCells·availability·기존 요청/매칭 스냅샷을 수정하지 않는다. 수락은 원래 요청 스냅샷과 기존 충돌 트랜잭션을 유지한다.

## 검색과 신청

`remainingSlots`·`referenceWindow`를 검색과 SearchCandidateResolver가 공유한다. 후보별 ACTIVE 구간도 뺀 뒤 겹침을 계산한다. FirestoreMatchStore의 confirmed 쿼리는 실제 날짜 범위 8일로 제한하고, 신청에서는 문서뿐 아니라 이 쿼리도 tx.get을 주입한다. 기존 사용자 guard·한도·차단·중복·수락 충돌 검사는 유지한다.

기존 matches의 participantUids(CONTAINS)·meetingDate 인덱스를 재사용한다. 날짜 범위 쿼리 후 ACTIVE만 메모리에서 거른다. 최초 PR에서 추가한 participantUids·status·meetingDate 인덱스는 리뷰 보완에서 제거했다. 신규 인덱스·Rules·권한 추가 없음. 기존 인덱스의 운영 준비 상태는 실제 배포 전에 별도 확인한다.

### 잘못된 점유 정보와 조회 비용 (#171 리뷰)

- ACTIVE 시간 형식이 잘못된 후보는 검색에서 그 후보 전체를 제외하고 정상 후보 검색을 계속한다. 잘못된 행만 버리고 나머지를 정상 공강으로 취급하면 알 수 없는 점유를 비어 있다고 볼 수 있어, 보수적으로 후보를 제외한다.
- 검색자 본인의 점유 정보가 잘못되면 오류를 유지한다. 자신의 기준 시간을 안전하게 결정할 수 없으므로 NO_FREE_SLOT/빈 결과로 바꾸지 않는다.
- 신청 재검증의 confirmed()는 같은 형식 오류를 계속 거부하며 수락 트랜잭션의 INVALID_MATCH·충돌 검사도 유지한다. 오류 시 요청 생성/수락·기존 스냅샷 변경 없음.
- 후보 데이터 오류 전용 예외만 격리한다. Firestore 통신/권한/쿼리 장애는 검색 오류로 전파하며 성공한 빈 결과로 숨기지 않는다. ENDED 행은 점유 검증 전에 제외한다.
- 남은 구간 계산 때문에 matches 조회가 검색자 1회 + 후보 최대 200회 추가된다. 후보별 조회는 서로 다른 사용자에 대한 것이며 양측이 포함된 같은 문서를 중복해서 읽을 수도 있다. 실제 읽기량은 조회 횟수가 아니라 결과 문서 수 등에 따라 달라진다.
- 기존 인덱스 재사용으로 8일 범위의 ENDED 행도 읽은 후 버린다. 사용자가 늘거나 기록이 쌓이면 응답 시간·읽기량을 측정해 ACTIVE 전용 인덱스, 대상 범위 축소 또는 검증된 점유 요약을 별도 검토한다. 현재 변경으로 비용 상한이나 실시간 갱신을 보장하지 않는다.

### 검색 후 시간이 바뀐 경우 — 사용자 추가 결정

검색 당시와 신청 시 서버 계산 시간이 다르면 **신청하지 않고 재검색 안내**한다. 임의로 다른 시간으로 신청하지 않는다.

```text
createMatchRequest({candidateId, clientRequestId,
  expectedTime?: {meetingDate, startMinute, endMinute}})
```

expectedTime은 비교용이며 시간 결정권/UID가 아니다. 서버가 공강 원본·ACTIVE·필터를 재검증한 시간과 일치해야 생성한다. 다르면 CANDIDATE_CHANGED. 새 앱의 실제 검색 버튼은 이 값을 포함하며, 조건 불가(INVALID_CANDIDATE)도 재검색으로 안내한다. 목록에서는 다시 검색하고 상세에서는 닫아 메인 복귀 후 검색한다. 네트워크 오류는 기존 UUID로 재시도하며 이미 생성된 UUID는 조건이 바뀌어도 최초 요청을 반환한다.

기존 앱·계약 호출과 호환을 위해 생략은 허용한다. **검색 시간 변경 거부 UX는 새 앱을 설치해야 적용**된다. 새 앱 배포 전에 서버 createInput을 갱신해야 하며, 구 서버는 추가 필드를 strict 검사로 거부한다. 운영 배포는 이번 작업에서 하지 않는다.

## Android 재사용과 담당 영향

- FirebaseRequestRepository의 기존 matches 리스너에서 원본 매칭 시간으로 읽기 전용 activeMatches를 파생한다. 요청 리스너 도착과 분리하며 별도 Firebase 구독을 추가하지 않는다.
- MatchingFragment는 ACTIVE 목록 fingerprint가 바뀔 때만 검색을 무효화하고 250ms 동안 연속 변경을 합친다. 중복 조건 검색 방지·지연 응답 순번 검사를 유지하며 onStop에 리스너/예약을 해제한다. 타인 매칭 전체를 구독하지 않으며 신청 시 서버가 다시 검사한다.
- 시간표는 같은 모델을 구독한다. 현재 KST 주간에 해당하는 확정 약속만 별도 오버레이로 표시한다. 다른 주의 같은 요일에 그리지 않는다. 약속이 기존 공강 선택에서 제거되거나 새 수업과 겹쳐도 확정 약속 자체는 표시한다.
- 기본 월~금 격자를 유지하며 이번 주 주말 확정 약속이 있는 경우 기존 컬럼을 재사용해 토·일도 표시한다. 09~21시 밖의 약속도 기존 자동 범위 확장을 사용해 숨기지 않는다.
- 기존 TimetableWeekView·색상·격자·범례·상태 카드를 재사용한다. Figma [주간 보기](https://www.figma.com/design/jR1gI7EWb2WomXUuQvf67Z?node-id=41-24870)의 Selected 셀(진한 빨강·흰색 10sp)을 사용하되 의미가 명확하게 ‘확정된 매칭’으로 표시한다. 기존 화면과 자산은 재작성하지 않는다.
- 위 상태 카드도 원본 셀에서 ACTIVE를 뺀 남은 구간을 표시한다. 최소 시간은 현재 앱 매칭 필터 값(프로세스 기본 60)이며 실제 검색 판정은 서버 응답이 기준이다.
- E: 채팅·나가기·후기 계약 변경 없음. A·C·D·SM: 공통 검색/API·시간표 표시를 함께 검토한다. 최신 develop에 #161·#164가 병합되어 통합했다. #161의 케이스 k는 점유되지 않은 제3자의 기준 구간에서는 후보 부재만으로 다음 구간을 찾지 않는 기존 검증을 보존하면서, 점유된 검색자 본인은 다음 주 유효 구간으로 넘어가는 검증을 추가했다. #164의 프로필 태그 동기화·추천 이유 캐시와 이번 날짜/재검색 갱신을 모두 보존한다.

## 검증과 배포 구분

- 새 순수 서버 테스트: 60/90/120/150/180, 중복·겹친 점유, 다른 날짜·다음 주, 현재 시각·자정, 후보 없음, 검색/생성 계산 일치.
- 새 실제 Firestore 서비스 테스트: 검색·트랜잭션 생성 일치, 양측 점유, 수락 후 다른 구간·ENDED 후 반환, 원본/스냅샷 보존, 시간 변경 거부와 UUID 재시도.
- 기존 요청 후보·한도·수락 경합·상충/만료·종료 회귀를 함께 실행한다. 기존 ACTIVE 충돌 테스트는 남은 시간이 부족하면 INVALID_CANDIDATE가 되는 새 정책을 명시한다.
- Android JVM: 남은 구간·실제 주간·리스너 순서 무관 fingerprint. Pixel 10 Mock UI: 확정 블록 표시·정확한 높이·종료 후 제거·원본 공강 보존. 테스트 전 모드를 고르며 FirebaseApp.delete()를 쓰지 않는다.
- 실제 운영 검색·두 계정 수락·FCM·배포/인덱스 게시는 별도 승인 범위. 로컬 결과를 운영 성공으로 표시하지 않는다.
- 운영 반영 시 기존 participantUids·meetingDate 인덱스 READY 확인 → searchMatches/createMatchRequest 선택 배포 → 새 앱 순서가 필요하다. 신규 인덱스 대기는 제거했지만, 구 서버의 strict 입력 검사 때문에 서버 선반영 요구는 유지한다. AI 점수/캐시·기존 호출 제한은 그대로 사용한다. 병합·시연 앱 빌드·운영 배포 일정은 SM/팀 합의 후 진행한다.

실제 실행 수치는 완료 보고와 이 문서의 실행 기록에 남긴다.

## 실행 기록 (2026-12-01)

- Node 24 TypeScript 빌드 통과. 서버 단위 테스트 417개 통과.
- 로컬 demo Firestore/RTDB 5개 파일: 남은 공강·후보 재검증·요청 정책·정리·종료 52개 통과, 실패/skip 0. FCM·Gemini 호출 없음.
- Pixel 10의 Mock `ConfirmedTimetableDeviceTest` 및 `RequestButtonDeviceTest`: 11개 통과. 시간 변경 시 상세 닫기·요청 미생성·기존 지연 응답 경합, 확정 표시·종료 후 제거를 검증했다.
- Android assembleDebug/testDebugUnitTest/lintDebug/assembleDebugAndroidTest 성공. JVM 838개 통과, 실패/오류 0. 잘못된 매칭 status·날짜·소수 시간은 다른 행의 표시를 중단시키지 않는 회귀도 포함했다.
- 화면 증거: [Pixel 10 확정 매칭과 주변 공강](./screenshots/MATCHING-170/confirmed-timetable.png). 합성 데이터다. 촬영 시각에는 오늘 공강이 끝나 상태 카드는 다음 주 공강을 보여주고, 격자의 이번 주 약속은 ACTIVE 원본대로 표시한다.
- 실제 Firebase 운영 검색·신청·두 계정 수락·실기기 FCM·운영 배포/인덱스 게시는 실행하지 않았다.

## #171 리뷰 보완 검증 (2026-12-02)

- 최신 develop `bb2d3fc`를 통합했다. 충돌 3개(MatchSearchMapper, MatchingFragment, MatchCandidate)는 #164의 태그/추천 이유 동작과 #170의 시간 비교·점유 변경 재검색을 함께 보존해 해결했다.
- 신규 인덱스를 제거해 `firestore.indexes.json`은 통합한 develop과 동일하다. 운영 인덱스 READY 확인은 실행하지 않았다.
- Node 24 TypeScript 빌드 및 `vitest run --project unit`: 492개 통과.
- 로컬 `demo-bintime` Firestore/RTDB에서 remaining-matching·timetable-snapshot·request-candidates·request-policy·request-maintenance·end-match·requests 7개 파일: 80개 통과, 실패/skip 0. 잘못된 후보 5종 격리·본인 오류 차단·ENDED 제외·Firestore 장애 전파·수락 데이터 오류 차단을 포함한다.
- 추가한 k 기대값이 처음에는 기존 8일 범위 밖 날짜를 기대해 1개 실패했다. 범위 밖 NO_FREE_SLOT과 하루 뒤 범위 안 다음 주 탐색을 구분하도록 테스트를 바로잡은 뒤 위 80개를 다시 실행해 통과했다. 제품 검색 범위는 바꾸지 않았다.
- `:app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest` 성공, JVM 887개 통과(실패/오류 0).
- 보이는 Pixel 10에서 Mock 클래스를 별도 프로세스로 실행: FilterProfileTagsDeviceTest 7개, ConfirmedTimetableDeviceTest 1개, RequestButtonDeviceTest 10개, 총 18개 통과. 앱 데이터를 지우거나 운영 Firebase를 호출하지 않았다.
- `git diff --check` 및 스테이징 비밀정보 검사 통과. 로컬 통합 검증이며 원격 CI·운영 검색/두 계정 E2E·실제 FCM·병합/운영 배포 검증 결과와 구분한다. 병합/배포 일정·Freeze 예외는 팀 결정 대기다.

## #172 호환 테스트 주소 및 최신 develop 반영 (2026-12-02)

- develop `7b8d3e6`(#173 포함)을 충돌 없이 통합했다. #155 병합 `bcab600`과 #158 병합 `0fec084`는 이 브랜치와 origin/develop 양쪽의 선행 커밋임을 확인했다. PR 대상은 develop이다.
- ConfirmedTimetableDeviceTest의 합성 계정 주소를 `remaining170@kookmin.ac.kr`로 바꾸고 인증 결과 UID 확인을 추가했다. #172의 국민대 전용 정책과 호환된다. #172 전체 코드는 이 브랜치에 병합하지 않았다.
- 별도 로컬 Java 검사에서 #172의 실제 EmailVerificationState·MockAuthRepository·AuthRepository를 컴파일해 이전 주소 거절과 새 주소의 링크 인증 완료를 확인했다. 운영 Auth/메일은 호출하지 않았다.
- Android assembleDebug/testDebugUnitTest/lintDebug/assembleDebugAndroidTest 성공, JVM 887개 통과. Pixel 10의 수정된 ConfirmedTimetableDeviceTest 1개 통과(표시·종료 후 제거·원본 공강 보존).
- 새 Mock 화면 증거: [국민대 테스트 계정으로 확인한 확정 매칭 표시](./screenshots/MATCHING-170/confirmed-timetable-kmu.png). 촬영 시 오늘 공강은 지난 상태라 상단 카드는 다음 주 공강을 표시한다.
- MainActivity의 최소 시간 값은 동일 Activity 안의 매칭 필터와 시간표 상태 카드가 공유하며 회전 시 저장·복원한다. 실제 검색·신청의 시간 판정은 서버가 수행한다. 이번에는 동작 오류가 확인되지 않은 상태 전달 구조를 별도 리팩터링하지 않는다.
- 이번 추가 수정은 테스트·검증 문서이며 서버 기능 변경과 운영 배포는 없다. 새 커밋의 원격 CI는 푸시 후 별도로 확인한다.
