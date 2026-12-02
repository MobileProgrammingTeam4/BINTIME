# 시간표 인식 개선(improve/timetable-recognition)

이 문서는 `improve/timetable-recognition` 브랜치가 바꾼 것과 새 환경 변수, 실험·배포·되돌리는 방법을 정리한다.
모든 검증은 단위 테스트와 가짜 클라이언트로만 했다. 실제 Gemini·Firebase 호출, 배포는 하지 않았다.

## 바꾼 것

### 앱

| 작업 | 내용 |
|---|---|
| 1 | 같은 선택으로 다시 분석할 때 저장된 인식 결과에 수업이 0개면 검수를 열지 않고 이미 올린 이미지로 인식만 다시 한다(`TimetableUploadController.analyze`). 수업이 1개 이상이면 지금처럼 저장된 결과로 검수를 연다. 빈 결과는 검수를 마쳐도 이미지를 지우지 않는다(`onReviewFinished`). |
| 2 | 인식 중 진행 표시 아래에 "분석에 보통 10~30초 걸려요. 잠시만 기다려 주세요." 안내를 보인다(`timetable_upload_wait_hint`). |
| 3 | 이미지 업로드가 실패한 상태에서도 "직접 입력하기"를 보인다. 업로드 중에는 숨긴다(`RecognitionMessages.showsManualInput`). |
| 12 | Storage 업로드를 한 장씩이 아니라 최대 3장씩 동시에 올린다(`FirebaseTimetableImageRepository`). 한 장이라도 실패하면 진행 중인 업로드를 취소하고 묶음 전체를 실패로 알린 뒤 시작한 경로를 지운다. 경로 목록은 선택 순서와 같다. |

### 서버(functions)

| 작업 | 내용 |
|---|---|
| 4 | `ai_call` 로그에 `storageReadMs`, `quotaMs`, `geminiCallMs`, `imageBytes`, `thoughtsTokenCount`, `finishReason`, `thinkingLevel`, `mediaResolution` 를 더했다. 프롬프트·이미지 내용은 남기지 않는다. |
| 5 | 수업 하나가 틀려도 응답 전체를 거부하지 않는다. 틀린 수업만 빼고 `warnings` 에 "일부 수업을 읽지 못했습니다."를 한 번 넣는다. 원래 수업이 있었는데 남은 수업이 0개면 지금처럼 `AI_INVALID_OUTPUT`(재시도 대상). 수업 61개 이상, JSON 아님, 최상위 구조 오류는 지금처럼 거부한다. |
| 6 | `analyzeTimetable` 의 이미지 해상도·thinking 을 환경 변수로 덮어쓸 수 있다. |
| 11 | 이미지가 2장 이상이면 장별로 동시에 Gemini 를 부른다. 전체 제한 시간(100초)은 모든 호출이 같은 마감을 쓰고, 재시도 규칙(일시 오류 1회, 남은 시간이 절반 이상일 때만)은 장마다 따로 적용한다. 하루 호출량은 1회만 차감한다. 일부 장만 실패하면 성공한 장의 수업과 "일부 이미지를 읽지 못했습니다." 경고를 돌려준다. 모두 실패하면 시간 초과가 하나라도 있으면 `AI_TIMEOUT`, 아니면 마지막 오류. 로그에 `parallelCalls`, `parallelFailed` 를 남기고 토큰은 합계, `geminiCallMs` 는 가장 오래 걸린 호출이다. |
| 7 | 출력 압축 형식(compact). 모델이 수업을 `이름\|요일\|시작 HH:MM\|종료 HH:MM\|건물\|강의실\|신뢰도\|이미지번호` 한 줄로 답하고 서버가 기존 응답 형태로 바꾼다. 형식이 틀린 줄은 작업 5 규칙으로 그 수업만 버린다. 기본은 꺼짐(full). |
| 8 | `analyzeTimetable` 의 `minInstances: 1`, `cpu: 1` 은 시연 때만 쓰고 develop 에는 넣지 않았다. 필요하면 `functions/src/index.ts` 의 `analyzeTimetable` 옵션에 `minInstances`·`cpu` 를 넣고 `analyzeTimetable` 만 배포한다. `createAiCallable` 은 이 두 옵션을 받을 수 있다. |
| 9 | 느린 호출 헤지. 한 호출이 정한 시간 안에 끝나지 않으면 같은 요청을 한 번 더 보내고 먼저 끝난 쪽을 쓴다(다른 쪽은 취소). 기본은 꺼짐. 로그에 `hedged`(실제로 보낸 요청 수), `hedgeWon`(두 번째가 이긴 수)를 남긴다. |

앱 응답 계약(`{courses, warnings}`)은 바꾸지 않았다. 서버가 뺀 수업 수는 응답에 따로 싣지 않으므로 앱의 `droppedCount` 에는 들어가지 않고, 경고 문장으로만 알린다.

## 새 환경 변수

모두 `GEMINI_MODEL_ANALYZE_TIMETABLE` 과 같은 방식(`deps.taskModel`, 기본 `process.env`)으로 읽는다. 앞뒤 공백은 무시한다.

| 변수 | 값 | 기본값 | 설명 |
|---|---|---|---|
| `ANALYZE_TIMETABLE_PARALLEL` | `off`(또는 `false`, `0`) | 켜짐 | `off` 면 여러 장을 지금처럼 한 번에 보낸다. 1장은 언제나 한 번 호출이다. |
| `ANALYZE_TIMETABLE_FORMAT` | `full` \| `compact` | `full` | `compact` 면 출력 압축 형식. 그 밖의 값은 `full`. |
| `ANALYZE_TIMETABLE_RESOLUTION` | `LOW` \| `MEDIUM` \| `HIGH` \| `ULTRA_HIGH` | `ULTRA_HIGH` | 비었거나 틀린 값은 무시한다. |
| `ANALYZE_TIMETABLE_THINKING` | `MINIMAL` \| `LOW` \| `MEDIUM` \| `HIGH` | `LOW` | 비었거나 틀린 값은 무시한다. |
| `ANALYZE_TIMETABLE_HEDGE_MS` | 양의 정수(ms) | `0`(끔) | 예: `15000` 이면 15초 안에 끝나지 않은 호출에 한 번 더 보낸다. 제한 시간보다 길면 보내지 않는다. |

모델은 기존 `GEMINI_MODEL_ANALYZE_TIMETABLE`(비면 `GEMINI_MODEL`)을 그대로 쓴다.

## 실험하는 방법

평가 스크립트(`functions/scripts/eval-analyze-timetable.mjs`, 사용법은 `docs/BT-048.md` 「평가 스크립트」)는 이미지 한 장씩 보낸다. 이미지·결과 폴더는 저장소 밖에 두고, API 키는 현재 셸의 `GEMINI_API_KEY` 에만 둔다.

```bash
cd functions && npm run build

# 기존(full) 형식, thinking LOW, ULTRA 해상도
node scripts/eval-analyze-timetable.mjs --images <이미지 폴더> --out <결과 폴더> --model <모델 ID> \
  --thinking low --resolution ULTRA --yes

# 출력 압축(compact) 형식 비교
node scripts/eval-analyze-timetable.mjs --images <이미지 폴더> --out <결과 폴더> --model <모델 ID> \
  --thinking low --resolution ULTRA --format compact --yes

# thinking·해상도 조합 비교
node scripts/eval-analyze-timetable.mjs --images <이미지 폴더> --out <결과 폴더> --model <모델 ID> \
  --thinking minimal --resolution HIGH --repeat 3 --yes
```

- `--format` 기본값은 `full` 이고 기존 출력은 바뀌지 않는다. `compact` 일 때만 콘솔 설정 줄과 결과 JSON 의 `config.format` 에 표시한다.
- 스크립트는 셸의 `ANALYZE_TIMETABLE_FORMAT` 값을 쓰지 않고 `--format` 만 따른다.
- 스크립트는 장별 병렬·헤지를 쓰지 않는다(이미지 한 장씩 직접 호출). 병렬·헤지 효과는 배포 후 `ai_call` 로그의 `latencyMs`, `geminiCallMs`, `parallelCalls`, `hedged`, `hedgeWon` 으로 본다.

## 배포하는 방법

1. 환경 변수는 기존 모델 변수와 같은 곳에 둔다: 배포 프로젝트용 `functions/.env.<프로젝트 별칭>`(예: `GEMINI_MODEL_ANALYZE_TIMETABLE` 이 있는 파일). 필요한 값만 넣는다.

   ```dotenv
   # 기본값이면 적지 않아도 된다
   ANALYZE_TIMETABLE_PARALLEL=on
   ANALYZE_TIMETABLE_FORMAT=full
   ANALYZE_TIMETABLE_HEDGE_MS=0
   ```

2. 관리자 승인 뒤 `analyzeTimetable` 만 배포한다.

   ```bash
   cd functions && npm ci && npm run build
   firebase deploy --only functions:analyzeTimetable
   ```

3. 배포 뒤 `ai_call` 로그(`task: analyzeTimetable`)에서 `outcome`, `latencyMs`, `parallelCalls`, `parallelFailed`, `finishReason` 을 확인한다.

`minInstances`·`cpu`(작업 8)는 develop 에 넣지 않았다. 시연 때 넣어 배포하면 인스턴스 한 대를 계속 켜 두므로 비용이 든다.

## 되돌리는 방법

- 장별 병렬: `ANALYZE_TIMETABLE_PARALLEL=off` 로 다시 배포한다(코드 변경 없음).
- compact·헤지·해상도·thinking: 변수를 지우거나 기본값으로 두고 다시 배포한다.
- 최소 인스턴스·CPU: develop 에는 없다. 시연 때 넣었다면 `functions/src/index.ts` 의 `analyzeTimetable` 옵션에서 `minInstances`, `cpu` 를 지우고 `analyzeTimetable` 만 다시 배포한다.
- 코드 전체: 이 브랜치의 해당 커밋을 `git revert` 한다. 작업마다 커밋이 하나씩이라 따로 되돌릴 수 있다.
- 앱 변경(작업 1·2·3·12)은 서버 설정과 무관하며 되돌리려면 해당 커밋을 revert 한 뒤 앱을 다시 빌드한다.

## 가입 중 프로필 먼저 입력

가입 때 시간표 분석(보통 10~30초)을 기다리는 동안 프로필 입력 화면을 먼저 보여 줘 체감 대기 시간을 없앤다.

### 설계

- 프로필을 시간표보다 먼저 저장하지 않는다. 프로필만 있고 시간표가 없는 계정이 생기지 않게 하려는 것이다.
- 분석하는 동안 프로필 입력만 받아 메모리(앱 프로세스 안)에 두고, 시간표 저장이 끝난 뒤 같은 저장 경로(`ProfileSaveViewModel`)로 저장한다.
- 메모리에 둔 프로필이 없으면(프로세스 종료, 건너뜀) 지금과 똑같이 시간표 저장 뒤 프로필 화면(`MODE_CREATE`)을 연다.
- 마이 페이지의 프로필 수정과 시간표 새로 등록 흐름은 바꾸지 않는다.

### 동작 순서

1. 가입: `TimetableSelectModeActivity.forSignup(email)` → "이미지 업로드"는 `TimetableUploadActivity.forSignup(email)` 로 연다(가입 표시와 이메일을 extra 로 넘김). 마이 페이지 등 가입이 아닌 경로는 지금처럼 extra 없이 연다.
2. "분석하기" → `upload.analyze()` 결과가 `STARTED`(업로드·인식 시작) 또는 `RECOGNIZING`(올린 이미지로 인식만 다시)이고, 가입 중이고, `ENABLED` 이고, 이 이메일로 보관한 프로필이 없고, 이 화면에서 아직 연 적이 없으면 `ProfileSetupActivity`(`MODE_CREATE_DEFERRED`)를 연다. 판정은 `SignupProfileFirst.shouldOpenDeferredProfile`. "연 적 있음"은 `onSaveInstanceState` 에 두어 회전 뒤에도 다시 열지 않는다. `OPEN_REVIEW`(저장된 결과로 바로 검수)는 기다림이 없어 열지 않는다.
3. 미리 입력 화면은 `MODE_CREATE` 와 화면·검증이 같다. 버튼은 "입력 완료 (시간표 등록 후 저장돼요)". 제출하면 저장·사진 업로드 없이 `SignupProfileFirst.store()` 에 두고 `RESULT_OK` 로 닫는다. 뒤로는 `RESULT_CANCELED`. 어느 쪽이든 분석은 계속된다.
4. 프로필 화면이 떠 있는 동안 인식이 끝나면 결과를 두었다가 돌아온 뒤 검수 화면을 연다(입력 중에 검수 화면이 위로 뜨지 않게 `openRecognitionIfReady` 앞에 가드 한 줄을 넣었다). 돌아왔을 때 아직 분석 중이면 진행 표시가 그대로 보인다.
5. 검수 → 시간표 저장(`TimetableRegistrationActivity`) → `TimetableSelectModeActivity` 가 결과를 받으면 `SignupProfileFirst.afterTimetableSaved` 로 나눈다.
   - 가입 아님: 지금처럼 `RESULT_OK` 로 닫는다.
   - 가입, 보관한 프로필 없음: 지금처럼 `ProfileSetupActivity`(`MODE_CREATE`)를 연다.
   - 가입, 보관한 프로필 있음: `ProfileSaveViewModel` 로 저장한다(사진 압축·업로드, 중복 저장 방지는 프로필 화면과 같은 경로). 오프라인이면 시작하지 않는다. 저장 중에는 화면을 덮개로 막고 뒤로를 막는다. 성공하면 `MatchReasonCache.shared().clear()`, "프로필이 생성되었습니다!", 보관소 비움, `MainActivity`(NEW_TASK|CLEAR_TASK).
   - 저장 실패(오프라인 포함): 보관소를 두고 덮개에 실패 문구와 "다시 시도", "프로필 다시 입력하기"(보관소를 비우고 `MODE_CREATE`)를 보인다. 실패 상태는 회전 뒤에도 유지된다.

보관소를 비우는 곳: 프로필 저장 성공(여기와 `MODE_CREATE`), 가입 중 시간표 방식 선택 화면에서 다음으로 넘기지 않고 나갈 때, "프로필 다시 입력하기", 로그아웃·세션 만료(`SessionGuard`). 분석 실패나 직접 입력으로 바꾼 경우에는 비우지 않는다. 이메일은 대소문자·앞뒤 공백을 무시하고 비교해, 다른 가입 시도의 입력은 돌려주지 않는다.

### 끄는 방법

`signup/SignupProfileFirst.ENABLED` 를 `false` 로 바꾸고 다시 빌드한다. 업로드 화면에 가입 extra 를 넘기지 않고, 미리 입력 화면을 열지 않으며, 보관소가 있어도 시간표 저장 뒤 지금처럼 프로필 화면을 연다.

### 알려진 한계

- 보관소는 메모리에만 있다. 프로세스가 끝나면 입력이 사라지고 시간표 저장 뒤 기존 프로필 화면(빈 폼)이 열린다. 다시 입력해야 한다.
- 사진은 Uri 를 보관하지 않는다. 사진 선택기가 준 읽기 권한은 미리 입력 화면이 닫히면 사라질 수 있어, 제출할 때 그 화면에서 바로 압축(`ProfilePhotoCompressor`, UI 스레드 밖)한 JPEG 바이트를 메모리 보관소에 두고, 시간표 저장 뒤 그 바이트로 올린다(`ProfileSaveViewModel.save(…, byte[] …)`). 압축하는 동안 제출 버튼을 막는다. 압축에 실패하면 사진 없이 보관하고 "사진은 저장하지 못했어요. 나중에 마이 페이지에서 추가할 수 있어요."를 보인다. 바이트는 보관소를 비울 때 함께 사라진다. 프로필 화면(MODE_CREATE·MODE_EDIT)의 사진 저장은 그대로 Uri 를 저장할 때 압축한다. 구형 기기에서 실제로 확인하지는 않았다.
- AI 자기소개 작성 버튼은 미리 입력 모드에서도 그대로 둔다. `ProfileAiViewModel` 은 시간표를 읽지 못하거나 수업이 없으면 수업 이름 없이 요청하고(서버 `courseNames` 기본값 `[]`), 안내 문구도 "학과와 선택한 활동을 바탕으로 작성했어요"로 바뀐다. 그래서 오류·크래시 경로는 없지만, 아직 시간표가 저장되지 않아 수업 이름은 반영되지 않는다. 실제 서버 응답은 확인하지 않았다.
- 미리 입력 화면에서 저장 대신 보관만 하므로 그 화면에서는 오프라인 검사를 하지 않는다. 검사는 실제 저장 때 한다.

### 수동 확인 시나리오(AVD, 아직 실행하지 않음)

| 시나리오 | 기대 |
|---|---|
| 기본 흐름: 가입 → 이미지 선택 → 분석하기 → 프로필 입력·완료 → 인식 끝 → 검수 → 저장 | 프로필 화면 없이 "프로필이 생성되었습니다!" 뒤 메인. 프로필·사진이 마이 페이지에 보인다 |
| 분석보다 프로필을 먼저 끝냄 | 업로드 화면으로 돌아와 진행 표시가 이어지고, 인식이 끝나면 검수가 열린다 |
| 프로필 입력 중 분석이 끝남 | 검수가 프로필 위로 뜨지 않는다. 완료(또는 뒤로)하면 바로 검수가 열린다 |
| 분석 실패 → 직접 입력 | 프로필 화면이 다시 열리지 않는다. 직접 입력으로 저장하면 보관한 프로필이 저장되고 메인으로 간다 |
| 프로필 화면에서 뒤로 | 분석은 계속된다. 다시 분석해도 프로필 화면이 다시 열리지 않는다. 시간표 저장 뒤 지금처럼 프로필 화면(MODE_CREATE)이 열린다 |
| 저장 실패(비행기 모드로 시간표 저장 뒤 끊기 등) | 실패 문구와 두 버튼. "다시 시도"는 연결 뒤 저장, "프로필 다시 입력하기"는 빈 MODE_CREATE |
| 회전(프로필 입력 중, 저장 중, 실패 안내 중) | 프로필 화면이 두 번 열리지 않고, 저장·실패 안내가 유지된다 |
| 마이 페이지: 프로필 수정, 시간표 새로 등록 | 지금과 같다(미리 입력 화면이 열리지 않음) |
