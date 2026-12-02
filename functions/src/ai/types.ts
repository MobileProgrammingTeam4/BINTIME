import type { z } from "zod";
import type { GeminiMediaResolution, GeminiThinkingLevel, ModelClient, ModelRequest } from "./gemini";
import type { UsageStore } from "./usage";
import type { MatchAccess } from "./access";
import type { ChatContextAccess } from "./chatContext";
import type { PlaceStore } from "./placeStore";

export type AiMode = "mock" | "live";

export type TaskName =
  | "aiPing"
  | "analyzeTimetable"
  | "generateProfile"
  | "evaluateMatch"
  | "recommendPlace"
  | "suggestChatReplies";

/** 호출자 정보. uid 는 Callable 이면 Auth 토큰, 내부 호출이면 서버가 넣는다(요청 본문의 UID 는 쓰지 않는다). */
export interface AiContext {
  uid: string;
  requestId: string;
}

export interface AiDeps {
  mode: AiMode;
  /** live 모드에서 쓸 기본 모델 ID(GEMINI_MODEL). 작업이 geminiOptions.modelEnv 를 두지 않았거나 그 값이 비어 있으면 이 값. 비어 있으면 AI_UNAVAILABLE */
  model: string;
  /** 작업별 환경 변수(geminiOptions.modelEnv 와 작업 실험 설정 등) 읽기. 기본은 process.env. */
  taskModel?: (envName: string) => string | undefined;
  /** live 모드에서만 호출한다. 키가 없으면 AI_UNAVAILABLE 을 던진다. */
  modelClient: () => ModelClient;
  usage: UsageStore;
  matches: MatchAccess;
  /** BT-041 답장 추천이 읽는 채팅 맥락(matches 스냅샷 + RTDB 방). RTDB 는 처음 쓸 때 연결한다. */
  chatContext: ChatContextAccess;
  now: () => Date;
  sleep: (ms: number) => Promise<void>;
  /** 제한 시간 계산용 현재 시각(ms). 없으면 Date.now(). 테스트가 시계를 직접 움직일 때만 넣는다. */
  clockMs?: () => number;
  /** 학교 이메일 허용 접미사(ALLOWED_EMAIL_SUFFIXES). 비어 있으면 Callable 호출을 모두 거부한다. */
  allowedEmailSuffixes: readonly string[];
  /**
   * 기본 버킷의 파일을 읽는다(analyzeTimetable). 크기가 maxBytes 를 넘으면 내려받지 않고 bytes 없이 돌려준다.
   * Storage 오류는 바꾸지 않고 그대로 던진다(작업이 AiError 로 바꾼다).
   */
  readImage: (path: string, maxBytes: number) => Promise<StoredImage>;
  /** BT-042 장소 추천의 매칭·수업·저장된 추천. live recommendPlace 만 쓴다. 없으면 AI_UNAVAILABLE */
  places?: PlaceStore;
}

/** Storage 파일 메타데이터와 내용. bytes 는 크기 상한 이내일 때만 있다. */
export interface StoredImage {
  contentType: string | undefined;
  size: number;
  bytes?: Buffer;
}

/** Gemini 로 보내는 응답 스키마에 담을 범위. AiTask.geminiSchema 참고. */
export type GeminiSchemaMode = "full" | "typesOnly";

/**
 * 용도별 AI 작업 정의. 공통 처리(인증·검증·호출량·호출·형식 검증)는 gateway.runAiTask 가 맡고,
 * 각 작업은 계약(스키마)·권한 검사·Mock 응답·프롬프트만 정의한다.
 */
export interface AiTask<I, O> {
  name: TaskName;
  input: z.ZodType<I>;
  output: z.ZodType<O>;
  /** Gemini 호출 1회의 제한 시간 */
  timeoutMs: number;
  /** 사용자별 하루 최대 호출 수(Asia/Seoul 날짜 기준) */
  dailyLimit: number;
  /** 같은 사용자의 같은 작업 연속 호출 최소 간격(ms). 없으면 간격 제한 없음. 위반 시 AI_RATE_LIMITED */
  minIntervalMs?: number;
  /** 소유권·참여자 검사. 실패하면 AiError("PERMISSION_DENIED") 를 던진다. */
  authorize?: (input: I, ctx: AiContext, deps: AiDeps) => Promise<void>;
  /** 스키마로 표현하기 어려운 규칙(중복, 허용 목록 등). 위반하면 AiError("AI_INVALID_OUTPUT") 를 던진다. */
  verify?: (output: O, input: I, deps: AiDeps) => O;
  /**
   * live 응답(JSON)을 output 스키마 검사 전에 손본다. 예: analyzeTimetable 은 틀린 수업만 빼고 나머지를 살린다.
   * 살릴 수 없으면 AiError("AI_INVALID_OUTPUT") 를 던진다(재시도 대상). 없으면 응답을 그대로 검사한다.
   */
  normalizeOutput?: (raw: unknown, input: I) => unknown;
  /**
   * Gemini 응답 스키마(responseJsonSchema)에 실을 내용. 기본 "full" 은 output 스키마의 제약을 모두 보낸다.
   * "typesOnly" 는 숫자 범위·문자열 길이·배열 개수 같은 값 제약을 빼고 구조(타입·필수 필드·null 허용·추가 필드 금지)만 보낸다.
   * 큰 스키마에 제약이 많으면 Gemini 가 400 "too many states for serving" 으로 거부하므로, 그런 작업만 켠다.
   * 뺀 제약은 서버가 output 스키마와 verify 로 그대로 검사한다(어긋나면 AI_INVALID_OUTPUT).
   */
  geminiSchema?: GeminiSchemaMode;
  /** 작업별 Gemini 설정(BT-048). 없으면 기본 모델·모델 기본 해상도·기본 thinking 으로 보낸다. */
  geminiOptions?: GeminiOptions;
  /** 키 없이 계약대로 응답하는 Mock. 결과도 output 스키마·verify 를 통과해야 한다. */
  mock: (input: I, ctx: AiContext) => O;
  /** live 프롬프트. 없으면 AI_NOT_IMPLEMENTED(담당 이슈에서 추가). */
  buildRequest?: (input: I, ctx: AiContext, deps: AiDeps) => Promise<ModelRequest>;
  /**
   * live 모드에서 권한 검사 뒤, 하루 호출량을 차감하기 전에 부른다. 저장된 결과가 있으면 돌려주고(차감·Gemini 호출 없음),
   * 없으면 null. 호출해도 소용없는 요청(예: 열려 있는 장소가 없음)은 여기서 AiError 를 던져 횟수를 쓰지 않게 한다(BT-042).
   * 돌려준 값도 output 스키마·verify 를 통과해야 한다.
   */
  fromCache?: (input: I, ctx: AiContext, deps: AiDeps) => Promise<O | null>;
  /**
   * 모델에 보여줄 응답 스키마(작업 7 출력 압축). fromModel 과 함께 있고 useModelOutput 이 true(없으면 true)일 때만 쓴다:
   * Gemini 에 이 스키마를 보내고, 응답 JSON 을 fromModel 로 output 형태로 바꾼 뒤 normalizeOutput·output·verify 로 검사한다.
   * 나눠 보내는 호출(parallel)에서는 장별 응답마다 fromModel 을 먼저 적용한다.
   */
  modelOutput?: z.ZodType;
  /** 모델 응답(modelOutput 형태) → output 형태. 틀린 항목은 버리지 말고 틀린 채로 넘겨 수업별 검사가 처리하게 한다. */
  fromModel?: (raw: unknown, input: I) => unknown;
  /** modelOutput 을 이번 호출에 쓸지(환경 변수 등). 없으면 modelOutput 이 있을 때 항상 쓴다. */
  useModelOutput?: (deps: AiDeps) => boolean;
  /**
   * 요청을 여러 개로 나눠 동시에 보낸다(analyzeTimetable 은 이미지 한 장당 요청 하나). requests 가 2개 이상을 돌려줄 때만
   * 나누고, null 이나 1개 이하면 buildRequest 로 지금처럼 한 번 호출한다. 하루 호출량은 나눠도 1회만 차감한다.
   */
  parallel?: ParallelSplit<I, O>;
  /** live Gemini 결과가 검증을 통과한 뒤 저장한다. 실패해도 응답은 그대로 돌려준다(로그만 남김). */
  saveCache?: (output: O, input: I, ctx: AiContext, deps: AiDeps) => Promise<void>;
}

/** AiTask.parallel: 나누는 함수와 합치는 함수. */
export interface ParallelSplit<I, O> {
  /** 나눈 요청들. 나누지 않으면 null. 이미지는 authorize 에서 읽은 것을 다시 쓴다. */
  requests: (input: I, ctx: AiContext, deps: AiDeps) => Promise<ModelRequest[] | null>;
  /** index 번째 요청의 응답(JSON)을 검사해 그 부분의 결과로 바꾼다. 틀리면 AiError(AI_INVALID_OUTPUT, transient)를 던진다(그 호출만 재시도). */
  part: (raw: unknown, index: number, input: I) => O;
  /** 부분 결과(실패한 부분은 undefined, 요청 순서)를 합친다. 결과는 normalizeOutput·output 스키마·verify 를 거친다. */
  merge: (parts: Array<O | undefined>, input: I) => unknown;
}

/** 작업별 Gemini 설정. 모델 ID 는 코드에 두지 않고 서버 설정(환경 변수)으로 지정한다(AGENTS §6). */
export interface GeminiOptions {
  /** 이 작업만 쓸 모델 ID 를 담은 환경 변수 이름(예: GEMINI_MODEL_ANALYZE_TIMETABLE). 비어 있으면 GEMINI_MODEL */
  modelEnv?: string;
  mediaResolution?: GeminiMediaResolution;
  thinkingLevel?: GeminiThinkingLevel;
  /** 있으면 이 환경 변수 값(LOW|MEDIUM|HIGH|ULTRA_HIGH)이 mediaResolution 을 덮어쓴다. 비었거나 틀린 값은 무시 */
  mediaResolutionEnv?: string;
  /** 있으면 이 환경 변수 값(MINIMAL|LOW|MEDIUM|HIGH)이 thinkingLevel 을 덮어쓴다. 비었거나 틀린 값은 무시 */
  thinkingLevelEnv?: string;
  /**
   * 있으면 이 환경 변수 값(양의 정수 ms)만큼 기다려도 Gemini 호출이 끝나지 않을 때 같은 요청을 한 번 더 보내고(헤지)
   * 먼저 끝난 쪽을 쓴다. 비었거나 0·틀린 값이면 끈다.
   */
  hedgeMsEnv?: string;
}

export interface AiResponse<O> {
  task: TaskName;
  data: O;
  meta: {
    model: string;
    requestId: string;
    latencyMs: number;
    mock: boolean;
  };
}
