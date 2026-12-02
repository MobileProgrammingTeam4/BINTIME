# #176 — D 영역 알림 전송·요청·매칭 기록 보관 및 정리

- 이슈: https://github.com/MobileProgrammingTeam4/BINTIME/issues/176
- 관련: 개인정보 초안 #174, E 채팅 정리 제안 #175, [BT-019](./BT-019.md), [BT-031](./BT-031.md), [BT-039](./BT-039.md), [BT-045](./BT-045.md)
- 현재 단계: **코드·로컬 검증 준비. 운영 정리/배포/TTL/Scheduler 활성화는 하지 않음.**

## 1. 보관 기준과 구현 경계

| 대상 | 기준 | 이 브랜치의 처리 |
|---|---|---|
| `notificationPushJobs` | SENT/FAILED/SKIPPED로 최종 처리된 뒤 30일 | 종결 시각 기록, 30일 경계 재검증 후 삭제 가능 |
| 미성사 `matchRequests` | REJECTED/CANCELED(만료 포함)로 종결된 뒤 30일 | 연결 매칭·신고가 없을 때 내용 삭제, 중복 방지 해시만 남김 |
| PENDING 요청, PENDING/SENDING 푸시 | 진행 중 | 보관 기간으로 삭제하지 않음. 기존 만료·전송 재시도 정책을 먼저 적용 |
| ACCEPTED 요청 및 모든 `matches` | 연결된 채팅·후기 등 보관이 모두 종료된 뒤 | **현재 삭제 금지**. ENDED이거나 연관 문서가 없는 것만으로 보관 종료를 추정하지 않음 |
| 신고 관련 요청·매칭 | 신고 처리 완료 뒤 1년 제안 | 현 `reports`에는 합의된 완료 시각이 없어 **신고가 있으면 보존**. 임의 `RESOLVED`/`resolvedAt`으로 해제하지 않음 |
| 알림 목록·기기 토큰·설정 | 기존 탈퇴 정책 | 이번 정리 대상 아님. 푸시 작업 삭제가 앱 알림 이력을 지우지 않음 |
| 최소 중복 방지 기록 | 보관 종료 별도 합의 | 사용자 결정에 따라 서버 전용 해시 + 정리 시각만 유지. 식별 가능성이 있는 가명정보로 취급 |

**실제 운영에서 30일 뒤 자동 삭제되고 있다는 뜻이 아니다.** 기간의 팀 확정, 검증·리뷰, 실행기 연결/승인 배포와 운영 결과 확인을 마친 뒤 개인정보처리방침의 확정 문구에 반영한다. 현재 초안에는 제안·미활성 상태를 표시한다.

## 2. 스키마·기존 API 영향

- `notificationPushJobs.terminalAt`: 실제 전송 완료/최종 실패/건너뜀의 서버 Timestamp. 전송 기한인 `expiresAt`과 다르다. PENDING 재시도에는 기록하지 않는다.
- `matchRequests.terminalAt`: PENDING에서 수락·거절·취소·만료·차단·탈퇴로 전환할 때의 서버 Timestamp. 동일 처리 재시도는 이 시각을 바꾸지 않는다. ACCEPTED에도 시각을 기록하지만 정리 대상은 아니다.
- 알림 전송기는 여전히 자신이 점유한 SENDING/attempts만 종결할 수 있다. 탈퇴가 SKIPPED로 끝낸 결과를 늦은 전송 완료가 덮지 않는다.
- **과거 종결 시각이 없는 기록:** `createdAt`, `updatedAt`, `expiresAt`을 대체 기준으로 쓰지 않는다. 승인된 삭제 모드의 첫 관찰 시 `terminalAt=관찰 서버 시각`만 기록하고 30일을 추가 유예한다. 읽기 전용 로그 모드는 이 보정도 쓰지 않는다. null/문자열 등 잘못된 시각은 삭제하지 않고 점검 대상으로 둔다.
- `retiredMatchRequests/{requestId}`: `{ purgedAt: Timestamp }`만 저장. 문서 ID는 기존 `SHA-256(JSON.stringify([fromUid, clientRequestId]))`. UID·상대·목적·상태·시간 스냅샷은 저장하지 않는다. 잘못된 비해시 요청 ID는 자동 정리하지 않는다.
- `createMatchRequest`는 같은 트랜잭션에서 이 최소 기록을 읽고, 옛 UUID면 `REQUEST_RETIRED`로 거절한다. 새 신청은 재검색 후 새 UUID로 보낸다. 필수 입력/API 형태는 바뀌지 않는다.
- `retiredMatchRequests`는 기존 Rules 기본 거부를 사용한다. 앱 읽기·쓰기는 허용하지 않는다. 삭제 후 일반 요청 문서로 복구하는 클라이언트 쓰기도 기존대로 금지된다.
- 요청을 지울 때 쌍 단위 `matchRequestGuards`가 정확히 그 요청을 가리킬 때만 함께 제거한다. 새 요청을 가리키면 유지한다. `requestUserGuards`의 cooldown/revision은 변경하지 않는다.
- `reports`의 신고자·대상·matchId 조회에 복합 인덱스 정의를 추가한다. **정의 추가와 운영 인덱스 배포는 별개**다.

## 3. 코드 위치와 호출 계약

- `functions/src/retention/policy.ts`: 30일·상태·시각 판정과 모드. 값 없음/오타는 `log`, 명시적인 `delete`만 삭제, `off`는 읽기도 안 함.
- `functions/src/retention/service.ts`: `RetentionService(db, mode?, now?)`.
  - `runPage(cursor?, pageSize=25)`: 각 컬렉션 최대 25건, 푸시/요청 합계 최대 50건 조회. 후보마다 트랜잭션으로 상태·시각·연관 기록을 다시 읽는다.
  - 결과 `{ cursor, done, counts }`. 처음 cursor는 `{}`. 반환 cursor를 그대로 다음 호출에 전달한다. `null`인 컬렉션은 끝났다는 뜻이므로 다시 시작하지 않는다. `done=true`일 때 한 바퀴 완료.
  - 처리 오류는 페이지 전체를 실패시킨다. 호출자는 **성공한 결과만** 체크포인트로 저장한다. 부분 삭제 후 같은 페이지를 재시도해도 멱등 처리된다.
  - 오래된 순서로 고정 조회하지 않고 문서 키 커서로 훑으므로, 신고로 보존한 문서가 뒤쪽 정리 대상을 영구 차단하지 않는다. 대기 요청도 페이지 비용에 포함되므로 운영 주기·조회 비용을 실제 건수로 검토해야 한다.
  - 로그 모드는 Firestore 쓰기/삭제가 없다. 호출자가 커서 진행을 별도로 관리한다. 원문 데이터·UID·토큰·스냅샷을 로그로 출력하지 않고 결과의 상태별 개수만 사용한다.
- `functions/src/requests/service.ts`·`maintenance.ts`: 직접/자동 종결 시각, 중복 방지 조회.
- B 영역 `safety/block.ts`·`account/deleteAccount.ts`: 기존 로직은 유지하고 종결 시각만 같은 트랜잭션에 추가. B 리뷰 필요.

`functions/src/index.ts`에 정리 함수를 공개하지 않았고 기존 1분/5분 Scheduler에도 연결하지 않았다. **현재 develop의 기존 함수를 배포하는 것만으로 대량 정리가 시작되지 않는다.** 팀 승인 후 별도 실행기·체크포인트·주기·배치 비용·실패 감시를 검토하여 선택 배포해야 한다.

운영 활성화는 **`reports` 복합 인덱스 정의 배포 → 운영에서 READY 확인 → `log` 모드로 커서 전체 순회·신고 보존 조회와 실패 감시 확인 → 별도 승인 후 `delete` 모드 활성화** 순서로 진행한다. 인덱스가 없거나 아직 빌드 중이면 신고 보존 조회가 실패해 해당 페이지가 중단되므로, `delete` 모드를 먼저 켜지 않는다. 조회가 실패한 페이지는 성공한 체크포인트로 저장하거나 건너뛰지 않고 같은 커서로 재시도한다. 인덱스·Scheduler 배포와 모드 변경은 이 PR에서 실행하지 않는다.

## 4. B·E·SM 인수인계

1. **B 신고 담당:** `reports` 처리 완료 상태·서버 시각·재개/보존 연장 계약과 ‘완료 뒤 1년’ 확정 필요. 그 전에는 관련 기록을 삭제하지 않는다. 연결 matchId 신고와 양방향 `matchId=null` 프로필 신고를 보존 사유로 본다. 다른 상대 신고는 해당 요청을 막지 않는다. 프로필 신고의 보존 범위 축소는 B/SM 합의 뒤 별도 반영한다.
2. **E 채팅/후기 담당 (#175):** 채팅 정리가 `matches`를 먼저 지우면 안 된다. `getMatchReview`가 참여자·시간 조회에 matches를 사용한다. 방/후기/장소 결과와 연결·복구 작업의 보관 완료를 서버에서 확인할 계약을 합의해야 D의 최종 정리를 켤 수 있다. 문서가 우연히 없다는 이유로 완료로 판단하지 않는다.
3. **D 후속:** 해당 계약이 정해지면 ACCEPTED 요청·ENDED 매칭의 최종 정리와 복구 작업 정리를 한 묶음으로 구현/검증한다. 지금은 삭제하지 않는다.
4. **SM:** 기간 최종 확정, 해시 중복 방지 기록의 종료 기준, 신고 보존 범위, 정리 실행 주기·조회량/비용·감시, 운영 실행 승인 후 개인정보처리방침 확정·게시 순서 관리.
5. 회원 탈퇴 시 개인 알림 데이터·토큰 삭제와 상대 기록 보존을 바꾸지 않았다. 최소 해시는 탈퇴 UID를 값으로 저장하지 않으며 이번 단계에서 자동 삭제하지 않는다. 최종 삭제 계약과 법적 문구는 담당자가 검토해야 한다.

## 5. 검증

- Functions 빌드: `npm run build`
- 단위: `npm test` (`test/retention.test.ts` 포함)
- `functions/`에서 로컬 demo Firestore·RTDB 실행: `firebase emulators:exec --project demo-bintime --only firestore,database "node node_modules/vitest/vitest.mjs run emulator-tests/retention.test.ts"`. 기본 Firebase 설정은 상위 디렉터리에서 읽는다. 기존 회귀 파일도 검증할 때는 같은 명령의 Vitest 인자에 대상 파일을 추가한다.
- 전용 통합 테스트 `functions/emulator-tests/retention.test.ts`: 읽기 전용/꺼짐, 30일 경계, 레거시 유예, 진행 중 작업 보존, 요청 삭제와 해시의 원자성·UUID 재생성 차단, 새 guard/cooldown 보존, ACCEPTED/matches 보존, 연관 매칭·신고 보존, 커서 순회, 오래된 페이지 재조회, 서버 전용 접근 검증.
- 기존 요청·만료·알림·차단·탈퇴 테스트로 종결 시각과 기존 흐름 회귀 확인. 실제 실행 결과는 이슈/PR에 기록.
- **미실행:** 운영 삭제/마이그레이션·TTL·인덱스 게시·Scheduler 배포·확정 매칭/채팅/후기 최종 삭제. UI 변경이 없어 Android/AVD 검증 대상은 아님.
