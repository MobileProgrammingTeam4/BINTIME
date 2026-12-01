# Issue #170 — 확정 약속을 제외한 남은 공강 검색과 시간표 표시

이 작업은 A·C·D 범위를 나누지 않는 사용자 승인 통합 후속이다. 기준 develop `bcab600`.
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

추가 인덱스: matches의 participantUids(CONTAINS)·status·meetingDate. Rules·권한 추가 없음.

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
- E: 채팅·나가기·후기 계약 변경 없음. A·C·D·SM: 공통 검색/API·시간표 표시와 #161의 기존 케이스 k 기대값 갱신을 함께 검토해야 한다. #161은 별도 미병합 PR이므로 파일을 이 브랜치에 복제하지 않는다. 통합 시 기존 정책 기대값을 새 회귀로 대체해야 한다.

## 검증과 배포 구분

- 새 순수 서버 테스트: 60/90/120/150/180, 중복·겹친 점유, 다른 날짜·다음 주, 현재 시각·자정, 후보 없음, 검색/생성 계산 일치.
- 새 실제 Firestore 서비스 테스트: 검색·트랜잭션 생성 일치, 양측 점유, 수락 후 다른 구간·ENDED 후 반환, 원본/스냅샷 보존, 시간 변경 거부와 UUID 재시도.
- 기존 요청 후보·한도·수락 경합·상충/만료·종료 회귀를 함께 실행한다. 기존 ACTIVE 충돌 테스트는 남은 시간이 부족하면 INVALID_CANDIDATE가 되는 새 정책을 명시한다.
- Android JVM: 남은 구간·실제 주간·리스너 순서 무관 fingerprint. Pixel 10 Mock UI: 확정 블록 표시·정확한 높이·종료 후 제거·원본 공강 보존. 테스트 전 모드를 고르며 FirebaseApp.delete()를 쓰지 않는다.
- 실제 운영 검색·두 계정 수락·FCM·배포/인덱스 게시는 별도 승인 범위. 로컬 결과를 운영 성공으로 표시하지 않는다.
- 운영 반영 시 새 인덱스 READY 확인 → searchMatches/createMatchRequest 선택 배포 → 새 앱 순서가 필요하다. AI 점수/캐시·기존 호출 제한은 그대로 사용한다.

실제 실행 수치는 완료 보고와 이 문서의 실행 기록에 남긴다.

## 실행 기록 (2026-12-01)

- Node 24 TypeScript 빌드 통과. 서버 단위 테스트 417개 통과.
- 로컬 demo Firestore/RTDB 5개 파일: 남은 공강·후보 재검증·요청 정책·정리·종료 52개 통과, 실패/skip 0. FCM·Gemini 호출 없음.
- Pixel 10의 Mock `ConfirmedTimetableDeviceTest` 및 `RequestButtonDeviceTest`: 11개 통과. 시간 변경 시 상세 닫기·요청 미생성·기존 지연 응답 경합, 확정 표시·종료 후 제거를 검증했다.
- Android assembleDebug/testDebugUnitTest/lintDebug/assembleDebugAndroidTest 성공. JVM 838개 통과, 실패/오류 0. 잘못된 매칭 status·날짜·소수 시간은 다른 행의 표시를 중단시키지 않는 회귀도 포함했다.
- 화면 증거: [Pixel 10 확정 매칭과 주변 공강](./screenshots/MATCHING-170/confirmed-timetable.png). 합성 데이터다. 촬영 시각에는 오늘 공강이 끝나 상태 카드는 다음 주 공강을 보여주고, 격자의 이번 주 약속은 ACTIVE 원본대로 표시한다.
- 실제 Firebase 운영 검색·신청·두 계정 수락·실기기 FCM·운영 배포/인덱스 게시는 실행하지 않았다.
