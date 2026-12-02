import { logger } from "firebase-functions";
import { z } from "zod";
import { MAX_ATTEMPTS, MIN_RETRY_BUDGET_RATIO, RETRY_DELAY_MS, seoulDateKey } from "./config";
import { AiError, describeError } from "./errors";
import type { GeminiMediaResolution, GeminiThinkingLevel, ModelCall, ModelClient, ModelResult, ModelUsage } from "./gemini";
import type { AiContext, AiDeps, AiResponse, AiTask, GeminiSchemaMode } from "./types";

/**
 * 모든 AI 기능의 공통 처리 순서.
 * 1 입력 검증 → 2 권한 검사 → 3 하루 호출량·최소 호출 간격 → 4 Mock 또는 Gemini 호출(제한 시간·재시도) → 5 응답 형식·규칙 검증 → 6 기록.
 * 인증(uid 확인)은 Callable 래퍼가 먼저 하고, 내부 호출은 서버가 uid 를 넣는다.
 */
export async function runAiTask<I, O>(
  task: AiTask<I, O>,
  rawInput: unknown,
  ctx: AiContext,
  deps: AiDeps,
): Promise<AiResponse<O>> {
  const startedAt = Date.now();
  if (!ctx.uid) throw new AiError("UNAUTHENTICATED");

  let outcome = "ok";
  let upstreamStatus: number | undefined;
  const stats: CallStats = { attempts: 0 };
  try {
    const input = parseInput(task, rawInput);
    if (task.authorize) {
      // analyzeTimetable 은 authorize 에서 Storage 이미지를 읽는다(storageReadMs).
      const authorizeStartedAt = Date.now();
      await task.authorize(input, ctx, deps);
      stats.storageReadMs = Date.now() - authorizeStartedAt;
    }

    // 저장된 결과는 호출량을 쓰지 않는다(BT-042). Mock 은 저장하지 않는다.
    if (deps.mode === "live" && task.fromCache) {
      const hit = await task.fromCache(input, ctx, deps);
      if (hit !== null) {
        const data = checkOutput(task, hit, input, deps);
        outcome = "cache";
        return { task: task.name, data, meta: { model: deps.model, requestId: ctx.requestId, latencyMs: Date.now() - startedAt, mock: false } };
      }
    }

    const now = deps.now();
    const quotaStartedAt = Date.now();
    const usage = await deps.usage.consume(
      ctx.uid,
      task.name,
      { dailyLimit: task.dailyLimit, minIntervalMs: task.minIntervalMs },
      seoulDateKey(now),
      now.getTime(),
    );
    stats.quotaMs = Date.now() - quotaStartedAt;
    if (usage === "DAILY_LIMIT") throw new AiError("QUOTA_EXCEEDED");
    // 연속 클릭·동시 요청. 잠시 후 다시 시도하면 되므로 retryable(AI_RATE_LIMITED 기본값)로 둔다.
    if (usage === "TOO_SOON") throw new AiError("AI_RATE_LIMITED", "min interval");

    let data: O;
    if (deps.mode === "mock") {
      data = checkOutput(task, task.mock(input, ctx), input, deps);
    } else {
      data = await callModel(task, input, ctx, deps, stats);
      if (task.saveCache) {
        await task.saveCache(data, input, ctx, deps).catch((error: unknown) =>
          logger.warn("ai_cache_save_failed", { task: task.name, requestId: ctx.requestId, ...describeError(error) }));
      }
    }
    return {
      task: task.name,
      data,
      meta: {
        model: deps.mode === "mock" ? "mock" : modelFor(task, deps),
        requestId: ctx.requestId,
        latencyMs: Date.now() - startedAt,
        mock: deps.mode === "mock",
      },
    };
  } catch (error) {
    outcome = error instanceof AiError ? error.reason : "INTERNAL";
    upstreamStatus = error instanceof AiError ? error.upstreamStatus : undefined;
    if (!(error instanceof AiError)) {
      logger.error("ai_unexpected_error", { task: task.name, requestId: ctx.requestId, ...describeError(error) });
    }
    throw error;
  } finally {
    // 프롬프트·응답 원문과 개인정보는 남기지 않는다.
    logger.info("ai_call", {
      task: task.name,
      uid: ctx.uid,
      requestId: ctx.requestId,
      mode: deps.mode,
      model: deps.mode === "mock" ? "mock" : modelFor(task, deps),
      outcome,
      // 실패 원인 진단용. Gemini HTTP 상태 코드만 남기고 오류 본문은 남기지 않는다.
      upstreamStatus,
      attempts: stats.attempts,
      retrySkipped: stats.retrySkipped,
      latencyMs: Date.now() - startedAt,
      promptTokens: stats.usage?.promptTokens,
      outputTokens: stats.usage?.outputTokens,
      totalTokens: stats.usage?.totalTokens,
      thoughtsTokenCount: stats.usage?.thoughtsTokens,
      finishReason: stats.finishReason,
      storageReadMs: stats.storageReadMs,
      quotaMs: stats.quotaMs,
      geminiCallMs: stats.geminiCallMs,
      imageBytes: stats.imageBytes,
      thinkingLevel: stats.thinkingLevel,
      mediaResolution: stats.mediaResolution,
      parallelCalls: stats.parallelCalls,
      parallelFailed: stats.parallelFailed,
      modelFormat: stats.modelFormat,
      hedged: stats.hedged,
      hedgeWon: stats.hedgeWon,
    });
  }
}

/** 작업이 쓸 모델 ID. 작업별 환경 변수가 비어 있으면 기본 모델(GEMINI_MODEL). */
export function modelFor<I, O>(task: AiTask<I, O>, deps: AiDeps): string {
  const env = task.geminiOptions?.modelEnv;
  const own = env ? taskEnv(deps, env) : undefined;
  return own || deps.model;
}

/** 작업별 환경 변수 값(앞뒤 공백 제거, 비면 undefined). 모델 변수와 같은 방식(deps.taskModel, 기본 process.env)으로 읽는다. */
export function taskEnv(deps: AiDeps, name: string): string | undefined {
  return (deps.taskModel ?? ((envName: string) => process.env[envName]))(name)?.trim() || undefined;
}

const MEDIA_RESOLUTIONS: readonly GeminiMediaResolution[] = ["LOW", "MEDIUM", "HIGH", "ULTRA_HIGH"];
const THINKING_LEVELS: readonly GeminiThinkingLevel[] = ["MINIMAL", "LOW", "MEDIUM", "HIGH"];

function pick<T extends string>(allowed: readonly T[], raw: string | undefined): T | undefined {
  const value = raw?.toUpperCase();
  return allowed.find((v) => v === value);
}

/** 실제로 보낼 해상도·thinking. 작업이 환경 변수를 두었고 값이 올바르면 그 값, 아니면 작업 기본값. */
export function geminiOptionsFor<I, O>(task: AiTask<I, O>, deps: AiDeps): {
  mediaResolution?: GeminiMediaResolution;
  thinkingLevel?: GeminiThinkingLevel;
} {
  const options = task.geminiOptions ?? {};
  const resolution = options.mediaResolutionEnv ? pick(MEDIA_RESOLUTIONS, taskEnv(deps, options.mediaResolutionEnv)) : undefined;
  const thinking = options.thinkingLevelEnv ? pick(THINKING_LEVELS, taskEnv(deps, options.thinkingLevelEnv)) : undefined;
  return { mediaResolution: resolution ?? options.mediaResolution, thinkingLevel: thinking ?? options.thinkingLevel };
}

function parseInput<I, O>(task: AiTask<I, O>, rawInput: unknown): I {
  const parsed = task.input.safeParse(rawInput ?? {});
  if (!parsed.success) {
    const fields = [...new Set(parsed.error.issues.map((issue) => issue.path.join(".") || "(root)"))];
    throw new AiError("INVALID_INPUT", "input schema", { fields });
  }
  return parsed.data;
}

/** 스키마와 작업별 규칙을 모두 통과해야 앱으로 돌려준다. */
function checkOutput<I, O>(task: AiTask<I, O>, candidate: unknown, input: I, deps: AiDeps): O {
  const parsed = task.output.safeParse(candidate);
  if (!parsed.success) throw new AiError("AI_INVALID_OUTPUT", "output schema", { transient: true });
  return task.verify ? task.verify(parsed.data, input, deps) : parsed.data;
}

/** 요청 하나(재시도 포함)의 기록 */
interface AttemptStats {
  attempts: number;
  usage?: ModelUsage;
  /** 일시적 오류였지만 다시 시도하지 않은 이유. budget: 남은 시간이 제한 시간의 절반보다 적었다. */
  retrySkipped?: "budget";
  /** 마지막 Gemini 시도 시간 */
  geminiCallMs?: number;
  finishReason?: string;
  /** 헤지를 켰을 때 실제로 보낸 Gemini 요청 수(원래 요청 + 헤지 요청, 모든 시도 합계). 끄면 없음 */
  hedged?: number;
  /** 헤지 요청이 먼저 끝나 그 결과를 쓴 횟수 */
  hedgeWon?: number;
}

interface CallStats extends AttemptStats {
  /** authorize 단계 시간(analyzeTimetable 은 Storage 읽기) */
  storageReadMs?: number;
  /** 하루 호출량 차감 시간 */
  quotaMs?: number;
  /** 요청에 실은 인라인 이미지의 원본 바이트 합(base64 길이로 계산). 이미지가 없으면 없음 */
  imageBytes?: number;
  /** 실제로 보낸 값 */
  thinkingLevel?: GeminiThinkingLevel;
  mediaResolution?: GeminiMediaResolution;
  /** 나눠 보낸 요청 수(AiTask.parallel). 나누지 않았으면 없음 */
  parallelCalls?: number;
  /** 나눠 보낸 요청 중 끝내 실패한 수 */
  parallelFailed?: number;
  /** 출력 압축(modelOutput)을 썼으면 "modelOutput" */
  modelFormat?: "modelOutput";
}

/** contents 안 inlineData(base64) 의 원본 바이트 합. 이미지가 없으면 undefined. 내용은 보지 않고 길이만 쓴다. */
export function inlineImageBytes(contents: unknown): number | undefined {
  let total = 0;
  let found = false;
  const list = Array.isArray(contents) ? contents : [contents];
  for (const content of list) {
    const parts = (content as { parts?: unknown } | null)?.parts;
    if (!Array.isArray(parts)) continue;
    for (const part of parts) {
      const data = (part as { inlineData?: { data?: unknown } } | null)?.inlineData?.data;
      if (typeof data !== "string") continue;
      found = true;
      const padding = data.endsWith("==") ? 2 : data.endsWith("=") ? 1 : 0;
      total += Math.floor((data.length * 3) / 4) - padding;
    }
  }
  return found ? total : undefined;
}

/** timeoutMs 를 뺀 Gemini 호출 내용. 시도마다 남은 시간으로 timeoutMs 를 붙인다. */
type BaseCall = Omit<ModelCall, "timeoutMs">;

async function callModel<I, O>(task: AiTask<I, O>, input: I, ctx: AiContext, deps: AiDeps, stats: CallStats): Promise<O> {
  if (!task.buildRequest) throw new AiError("AI_NOT_IMPLEMENTED", `${task.name} has no live prompt yet`);
  const model = modelFor(task, deps);
  if (!model) throw new AiError("AI_UNAVAILABLE", "GEMINI_MODEL is not set");
  const { mediaResolution, thinkingLevel } = geminiOptionsFor(task, deps);
  stats.thinkingLevel = thinkingLevel;
  stats.mediaResolution = mediaResolution;

  // 나눌 수 있는 작업(analyzeTimetable 여러 장)은 요청을 나눠 동시에 보낸다. 요청이 1개 이하면 지금처럼 한 번 호출.
  const split = task.parallel ? await task.parallel.requests(input, ctx, deps) : null;
  const request = split && split.length >= 2 ? undefined : await task.buildRequest(input, ctx, deps);
  const client = deps.modelClient();
  // 출력 압축(modelOutput): 모델에는 압축 스키마를 보이고 응답을 fromModel 로 원래 output 형태로 바꾼다.
  const compact = usesModelOutput(task, deps);
  stats.modelFormat = compact ? "modelOutput" : undefined;
  const jsonSchema = toGeminiSchema(compact ? task.modelOutput! : task.output, task.geminiSchema);
  const fromModel = (json: unknown) => (compact ? task.fromModel!(json, input) : json);
  const options = { model, mediaResolution, thinkingLevel, jsonSchema };

  // task.timeoutMs 는 재시도까지 포함한 전체 시간이다(#48). 두 번째 시도는 남은 시간만 쓴다.
  const clock = deps.clockMs ?? Date.now;
  const deadline = clock() + task.timeoutMs;
  if (!request) {
    return callParallel(task, input, deps, client, split!.map((r) => ({ ...r, ...options })), deadline, stats, fromModel);
  }

  stats.imageBytes = inlineImageBytes(request.contents);
  return callWithRetry(task, deps, client, { ...request, ...options }, deadline, task.timeoutMs, stats, (json) => {
    const converted = fromModel(json);
    return checkOutput(task, task.normalizeOutput ? task.normalizeOutput(converted, input) : converted, input, deps);
  });
}

/** 이번 호출에 출력 압축(modelOutput·fromModel)을 쓰는지. */
export function usesModelOutput<I, O>(task: AiTask<I, O>, deps: AiDeps): boolean {
  if (!task.modelOutput || !task.fromModel) return false;
  return task.useModelOutput ? task.useModelOutput(deps) : true;
}

/**
 * 나눈 요청을 모두 동시에 보낸다(Promise.allSettled). 모든 호출이 같은 마감(deadline)을 쓰고, 재시도 규칙은 호출마다 따로 적용한다.
 * 일부만 실패하면 성공한 결과를 합치고(task.parallel.merge), 모두 실패하면 시간 초과가 하나라도 있으면 그 AI_TIMEOUT, 아니면 마지막 오류.
 * 하루 호출량은 runAiTask 가 이미 한 번 차감했다(호출 수만큼 차감하지 않는다).
 */
async function callParallel<I, O>(
  task: AiTask<I, O>,
  input: I,
  deps: AiDeps,
  client: ModelClient,
  calls: BaseCall[],
  deadline: number,
  stats: CallStats,
  fromModel: (json: unknown) => unknown,
): Promise<O> {
  const parallel = task.parallel!;
  const clock = deps.clockMs ?? Date.now;
  const bytes = calls.map((call) => inlineImageBytes(call.contents)).filter((n): n is number => n !== undefined);
  stats.imageBytes = bytes.length ? bytes.reduce((a, b) => a + b, 0) : undefined;
  const perCall: AttemptStats[] = calls.map(() => ({ attempts: 0 }));
  const settled = await Promise.allSettled(
    calls.map((call, i) =>
      callWithRetry(task, deps, client, call, deadline, Math.max(1, deadline - clock()), perCall[i], (json) =>
        parallel.part(fromModel(json), i, input))),
  );
  summarize(perCall, stats);
  stats.parallelCalls = calls.length;
  const errors = settled.flatMap((s) => (s.status === "rejected" ? [toAiError(s.reason)] : []));
  stats.parallelFailed = errors.length;
  if (errors.length === calls.length) {
    throw errors.find((e) => e.reason === "AI_TIMEOUT") ?? errors[errors.length - 1];
  }
  const parts = settled.map((s) => (s.status === "fulfilled" ? s.value : undefined));
  const merged = parallel.merge(parts, input);
  return checkOutput(task, task.normalizeOutput ? task.normalizeOutput(merged, input) : merged, input, deps);
}

/** 호출별 기록을 ai_call 로그 하나로 모은다. 토큰은 합계, 시간·시도는 가장 큰 값. */
function summarize(perCall: AttemptStats[], stats: CallStats): void {
  const sum = (key: keyof ModelUsage) => {
    const values = perCall.map((s) => s.usage?.[key]).filter((n): n is number => n !== undefined);
    return values.length ? values.reduce((a, b) => a + b, 0) : undefined;
  };
  stats.attempts = Math.max(0, ...perCall.map((s) => s.attempts));
  const times = perCall.map((s) => s.geminiCallMs).filter((n): n is number => n !== undefined);
  stats.geminiCallMs = times.length ? Math.max(...times) : undefined;
  stats.usage = { promptTokens: sum("promptTokens"), outputTokens: sum("outputTokens"), totalTokens: sum("totalTokens"), thoughtsTokens: sum("thoughtsTokens") };
  const reasons = [...new Set(perCall.map((s) => s.finishReason).filter((r): r is string => !!r))];
  stats.finishReason = reasons.length ? reasons.join(",") : undefined;
  if (perCall.some((s) => s.retrySkipped)) stats.retrySkipped = "budget";
  const hedged = perCall.filter((s) => s.hedged !== undefined);
  if (hedged.length) {
    stats.hedged = hedged.reduce((a, s) => a + (s.hedged ?? 0), 0);
    stats.hedgeWon = hedged.reduce((a, s) => a + (s.hedgeWon ?? 0), 0);
  }
}

function toAiError(error: unknown): AiError {
  return error instanceof AiError ? error : new AiError("INTERNAL", String(error));
}

/** 헤지 대기 시간(ms). 작업이 환경 변수를 두었고 값이 양의 정수면 그 값, 아니면 0(끔). */
export function hedgeMsFor<I, O>(task: AiTask<I, O>, deps: AiDeps): number {
  const env = task.geminiOptions?.hedgeMsEnv;
  const raw = env ? taskEnv(deps, env) : undefined;
  if (!raw || !/^\d+$/.test(raw)) return 0;
  const value = Number(raw);
  return Number.isSafeInteger(value) && value > 0 ? value : 0;
}

/**
 * 헤지 호출(작업 9). 첫 요청이 hedgeMs 안에 끝나지 않으면 같은 요청을 남은 시간(마감까지)으로 한 번 더 보낸다.
 * 먼저 성공한 쪽을 쓰고 다른 쪽은 AbortController 로 취소한다. 헤지를 보내기 전에 첫 요청이 실패하면 그 오류를 그대로 던지고,
 * 둘 다 실패하면 첫 요청의 오류를 던진다(오류 분류·재시도 규칙은 호출한 쪽이 지금처럼 적용한다).
 */
function generateHedged(
  client: ModelClient,
  call: ModelCall,
  hedgeMs: number,
  deadline: number,
  clock: () => number,
  stats: AttemptStats,
): Promise<ModelResult> {
  return new Promise<ModelResult>((resolve, reject) => {
    const controllers: AbortController[] = [];
    const errors: unknown[] = [];
    let settled = 0;
    let done = false;
    let timer: ReturnType<typeof setTimeout> | undefined;

    const send = (index: number, timeoutMs: number) => {
      const controller = new AbortController();
      controllers[index] = controller;
      stats.hedged = (stats.hedged ?? 0) + 1;
      client.generate({ ...call, timeoutMs, abortSignal: controller.signal }).then(
        (result) => {
          settled++;
          if (done) return;
          done = true;
          if (timer) clearTimeout(timer);
          if (index === 1) stats.hedgeWon = (stats.hedgeWon ?? 0) + 1;
          controllers.forEach((c, i) => { if (i !== index) c.abort(); });
          resolve(result);
        },
        (error: unknown) => {
          settled++;
          errors[index] = error;
          if (done) return;
          // 헤지를 보내지 않았으면(한 요청뿐) 바로, 보냈으면 둘 다 끝났을 때 실패로 끝낸다.
          if (controllers.length === 1 || settled === controllers.length) {
            done = true;
            if (timer) clearTimeout(timer);
            reject(errors[0] ?? error);
          }
        },
      );
    };

    send(0, call.timeoutMs);
    timer = setTimeout(() => {
      timer = undefined;
      if (done) return;
      const remaining = deadline - clock();
      if (remaining <= 0) return;
      send(1, remaining);
    }, hedgeMs);
  });
}

/**
 * 요청 하나를 보내고 일시적 오류면 한 번 다시 보낸다(남은 시간이 제한 시간의 절반 이상일 때만).
 * parse 는 응답 JSON 을 결과로 바꾸고, 틀리면 AiError 를 던진다(transient 면 재시도).
 */
async function callWithRetry<I, O, R>(
  task: AiTask<I, O>,
  deps: AiDeps,
  client: ModelClient,
  call: BaseCall,
  deadline: number,
  firstTimeoutMs: number,
  stats: AttemptStats,
  parse: (json: unknown) => R,
): Promise<R> {
  const clock = deps.clockMs ?? Date.now;
  const hedgeMs = hedgeMsFor(task, deps);
  if (hedgeMs > 0) {
    stats.hedged = 0;
    stats.hedgeWon = 0;
  }
  let lastError: AiError = new AiError("AI_UNAVAILABLE");
  for (let attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
    stats.attempts = attempt;
    const timeoutMs = attempt === 1 ? firstTimeoutMs : Math.max(1, deadline - clock());
    const attemptStartedAt = clock();
    try {
      let result;
      try {
        result = hedgeMs > 0
          ? await generateHedged(client, { ...call, timeoutMs }, hedgeMs, deadline, clock, stats)
          : await client.generate({ ...call, timeoutMs });
      } finally {
        stats.geminiCallMs = clock() - attemptStartedAt;
      }
      stats.usage = result.usage;
      stats.finishReason = result.finishReason;
      let json: unknown;
      try {
        json = JSON.parse(result.text ?? "");
      } catch {
        throw new AiError("AI_INVALID_OUTPUT", "not json", { transient: true });
      }
      return parse(json);
    } catch (error) {
      lastError = toAiError(error);
      // 시간 초과(우리 타이머·Google 마감 504)는 transient 가 아니라 재시도하지 않는다.
      if (!lastError.transient || attempt === MAX_ATTEMPTS) break;
      // 기다린 뒤 남을 시간이 제한 시간의 절반보다 적으면 다시 보내도 시간 초과로 끝나기 쉬우므로 첫 오류를 그대로 돌려준다.
      if (deadline - clock() - RETRY_DELAY_MS < task.timeoutMs * MIN_RETRY_BUDGET_RATIO) {
        stats.retrySkipped = "budget";
        break;
      }
      await deps.sleep(RETRY_DELAY_MS);
    }
  }
  throw lastError;
}

/**
 * Gemini responseJsonSchema 로 보낼 JSON Schema. $schema 같은 메타 키는 뺀다.
 * mode "typesOnly" 는 값 제약({@link VALUE_CONSTRAINT_KEYS})을 모든 하위 스키마에서 뺀다(AiTask.geminiSchema 참고).
 */
export function toGeminiSchema(schema: z.ZodType, mode: GeminiSchemaMode = "full"): unknown {
  const json = z.toJSONSchema(schema) as Record<string, unknown>;
  delete json.$schema;
  if (mode === "typesOnly") stripValueConstraints(json);
  return json;
}

/** "typesOnly" 에서 빼는 값 제약 키워드. type·required·anyOf·additionalProperties 같은 구조는 남긴다. */
const VALUE_CONSTRAINT_KEYS = [
  "minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum", "multipleOf",
  "minLength", "maxLength", "pattern", "format",
  "minItems", "maxItems",
] as const;

/**
 * 스키마 노드만 따라가며 값 제약 키워드를 지운다. properties 의 키는 필드 이름이므로
 * (예: 필드 이름이 "maximum" 이어도) 지우지 않고 그 값(하위 스키마)만 따라간다.
 */
function stripValueConstraints(node: unknown): void {
  if (!node || typeof node !== "object" || Array.isArray(node)) return;
  const schema = node as Record<string, unknown>;
  for (const key of VALUE_CONSTRAINT_KEYS) delete schema[key];
  for (const key of ["properties", "$defs", "definitions"]) {
    const map = schema[key];
    if (map && typeof map === "object") Object.values(map).forEach(stripValueConstraints);
  }
  for (const key of ["items", "additionalProperties", "not"]) stripValueConstraints(schema[key]);
  for (const key of ["anyOf", "oneOf", "allOf", "prefixItems"]) {
    const list = schema[key];
    if (Array.isArray(list)) list.forEach(stripValueConstraints);
  }
}
