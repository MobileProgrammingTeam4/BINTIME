package com.team4.bintime.timetable;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.team4.bintime.data.model.Timetable;
import com.team4.bintime.data.recognition.RecognitionFailure;
import com.team4.bintime.data.recognition.RecognitionFailure.Reason;
import com.team4.bintime.data.recognition.RecognitionParser;
import com.team4.bintime.data.recognition.RecognitionResult;
import com.team4.bintime.data.recognition.RecognitionReview;
import com.team4.bintime.data.repository.AsyncTimetableRepository;
import com.team4.bintime.data.repository.MockAsyncTimetableRepository;
import com.team4.bintime.data.repository.MockTimetableImageRepositoryAccess;
import com.team4.bintime.data.repository.MockTimetableRepositoryImpl;
import com.team4.bintime.data.repository.TimetableFailure;

import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.TreeSet;

/**
 * [BT-057] 저장 전 확인과 수동 수정(E), 인식 실패(D) 뒤 수동 등록. 업로드 컨트롤러 → 검수 draft → 교체 확인을
 * 이어서 실행하고, 시간표 저장소에 쓰기가 있었는지 기록으로 확인한다. 저장은 등록 화면이 쓰는 replaceCourses 를
 * 테스트가 직접 부른다. 화면(Activity) 이동·버튼·뒤로 가기는 실행하지 않는다(docs/BT-057.md AVD 확인 절차).
 */
public class RecognitionBeforeSaveTest {

    private static final String UID = "uid-bt057";

    private final Queue<Runnable> background = new ArrayDeque<>();
    private final MockTimetableImageRepositoryAccess images = new MockTimetableImageRepositoryAccess(UID);
    private final List<TimetableUploadScreen> screens = new ArrayList<>();
    /** 시간표 저장소에 들어온 호출 이름(준비·조회 제외). */
    private final List<String> repoCalls = new ArrayList<>();
    /** 다음 인식 응답: RecognitionFailure 또는 Callable 응답. */
    private Object nextResponse;
    private int recognitions;

    private MockAsyncTimetableRepository store;
    private AsyncTimetableRepository recorded;
    private TimetableUploadController<String> controller;

    @Before
    public void setUp() {
        MockTimetableRepositoryImpl.getInstance().resetToMockData();
        store = new MockAsyncTimetableRepository(MockTimetableRepositoryImpl.getInstance(), () -> UID);
        save(store, manualDraft("기존 과목"));
        recorded = (AsyncTimetableRepository) Proxy.newProxyInstance(
                AsyncTimetableRepository.class.getClassLoader(), new Class<?>[]{AsyncTimetableRepository.class},
                (proxy, method, args) -> {
                    repoCalls.add(method.getName());
                    return method.invoke(store, args);
                });
        controller = new TimetableUploadController<>(images.repository(), (paths, callback) -> {
            recognitions++;
            if (nextResponse instanceof RecognitionFailure) {
                callback.onError((RecognitionFailure) nextResponse);
            } else {
                // 실제 저장소(FirebaseTimetableRecognitionRepository)와 같은 파서·같은 실패 사유를 쓴다.
                RecognitionResult result = RecognitionParser.parseCallable(nextResponse, paths.size());
                if (result == null) callback.onError(RecognitionFailure.of(Reason.AI_INVALID_OUTPUT));
                else callback.onSuccess(result);
            }
            return () -> { };
        }, background::add, Runnable::run, image -> null,
                (image, limit) -> TimetableImageCompressor.Result.ok(new byte[10]), screens::add);
    }

    private static Map<String, Object> course(String name, int day, int start, int end) {
        Map<String, Object> c = new HashMap<>();
        c.put("name", name);
        c.put("dayOfWeek", day);
        c.put("startMinute", start);
        c.put("endMinute", end);
        c.put("building", null);
        c.put("room", "강의실 1");
        c.put("confidence", 0.9);
        c.put("sourceImageIndex", 0);
        return c;
    }

    private static Map<String, Object> response(Object... courses) {
        Map<String, Object> data = new HashMap<>();
        data.put("courses", Arrays.asList(courses));
        data.put("warnings", Collections.emptyList());
        return Collections.singletonMap("data", data);
    }

    private static TimetableDraft manualDraft(String name) {
        TimetableDraft draft = new TimetableDraft(Collections.emptyList()).markReplacesExisting();
        draft.courses.add(new Course(name, "강의실 9", "금", "15:00", "16:00"));
        return draft;
    }

    /** 업로드와 인식을 끝까지 실행한다. */
    private void recognize(Object response) {
        nextResponse = response;
        controller.select(Collections.singletonList("image-" + screens.size()));
        runBackground();
        assertEquals(TimetableUploadController.AnalyzeResult.STARTED, controller.analyze());
        runBackground();
    }

    private void runBackground() {
        while (!background.isEmpty()) background.poll().run();
    }

    private TimetableUploadScreen last() {
        return screens.get(screens.size() - 1);
    }

    /** 등록 화면의 저장(replaceCourses)과 같은 변환·호출. */
    private static void save(AsyncTimetableRepository repository, TimetableDraft draft) {
        boolean[] done = {false};
        repository.replaceCourses(TimetableDraftMapper.toCourses(draft), new AsyncTimetableRepository.Callback<Void>() {
            @Override
            public void onSuccess(Void result) {
                done[0] = true;
            }

            @Override
            public void onError(TimetableFailure failure) {
                throw new AssertionError(failure.getCode());
            }
        });
        assertTrue(done[0]);
    }

    /** 저장된 수업 이름(정렬). 기록용 저장소를 거치지 않는다. */
    private List<String> storedNames() {
        Timetable[] got = {null};
        TimetableLoader.loadOnce(store, new AsyncTimetableRepository.Callback<Timetable>() {
            @Override
            public void onSuccess(Timetable result) {
                got[0] = result;
            }

            @Override
            public void onError(TimetableFailure failure) {
                throw new AssertionError(failure.getCode());
            }
        });
        assertNotNull(got[0]);
        TreeSet<String> names = new TreeSet<>();
        for (com.team4.bintime.data.model.Course c : got[0].getCourses()) names.add(c.getName());
        return new ArrayList<>(names);
    }

    private void assertNothingSaved() {
        assertEquals(Collections.singletonList("기존 과목"), storedNames());
        assertFalse(repoCalls.contains("replaceCourses"));
    }

    /** 교체 확인까지 진행하고 화면이 받은 호출을 돌려준다. */
    private List<String> pressNext(TimetableDraft draft) {
        List<String> calls = new ArrayList<>();
        TimetableReplaceCheck.begin(() -> true, draft.replacesExisting(), recorded, new TimetableReplaceCheck.Start() {
            @Override
            public void offline() {
                calls.add("offline");
            }

            @Override
            public void proceed() {
                calls.add("proceed");
            }

            @Override
            public void saveWithoutConfirm() {
                calls.add("save");
            }

            @Override
            public void confirmWithCount(int count) {
                calls.add("confirm:" + count);
            }

            @Override
            public void confirmUnknown() {
                calls.add("unknown");
            }
        });
        return calls;
    }

    // ── E1. 검수 전 미반영 ─────────────────────────────────────

    @Test
    public void e1_recognizedCourses_areNotSaved_untilReplaceIsConfirmed() {
        recognize(response(course("과목 A", 1, 540, 630), course("과목 B", 2, 540, 630)));
        TimetableDraft draft = RecognitionDrafts.toDraft(controller.takeRecognition());
        assertTrue(RecognitionReview.canConfirm(RecognitionDrafts.check(draft)));
        assertNothingSaved();

        // 검수 확인 뒤 "다음"을 눌러도 기존 수업이 있으면 교체 확인이 먼저다. 저장소에는 읽기만 간다.
        assertEquals(Collections.singletonList("confirm:1"), pressNext(draft));
        assertEquals(Collections.singletonList("countCoursesFromServer"), repoCalls);
        assertNothingSaved();

        save(recorded, draft);
        assertEquals(Arrays.asList("과목 A", "과목 B"), storedNames());
    }

    /**
     * 화면 패키지에서 수업을 저장하는 코드가 등록 화면의 저장 경로뿐인지 소스로 확인한다. 업로드·검수 화면에
     * 저장 호출이 생기면 실패한다. 호출 이름만 찾는 검사라 실행 순서는 보지 않는다.
     */
    @Test
    public void e1_onlyRegistrationScreenStartsCourseSave() throws IOException {
        assertEquals(Collections.singleton("TimetableSaveViewModel.java"),
                filesContaining(".replaceCourses("));
        assertEquals(new TreeSet<>(Arrays.asList("TimetableRegistrationActivity.java", "TimetableSaveViewModel.java")),
                filesContaining("TimetableSaveViewModel"));
        for (String call : new String[]{".addCourse(", ".updateCourse(", ".deleteCourse("}) {
            assertEquals(call, Collections.emptySet(), filesContaining(call));
        }
    }

    private static TreeSet<String> filesContaining(String text) throws IOException {
        File dir = new File("src/main/java/com/team4/bintime/timetable");
        if (!dir.isDirectory()) dir = new File("app/src/main/java/com/team4/bintime/timetable");
        File[] files = dir.listFiles((d, name) -> name.endsWith(".java"));
        assertNotNull(dir.getAbsolutePath(), files);
        assertTrue(files.length > 0);
        TreeSet<String> found = new TreeSet<>();
        for (File file : files) {
            if (new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).contains(text)) {
                found.add(file.getName());
            }
        }
        return found;
    }

    // ── E2·E3. 수정 뒤 저장, 취소 ──────────────────────────────

    @Test
    public void e2_editDeleteAdd_thenSave_storesOnlyReviewedCourses() {
        recognize(response(course("과목 A", 1, 540, 630), course("과목 B", 2, 540, 630)));
        TimetableDraft draft = RecognitionDrafts.toDraft(controller.takeRecognition());

        Course edited = new Course("과목 C", "강의실 2", "월", "10:00", "11:00");
        edited.keepIdentityOf(draft.courses.get(0));
        draft.courses.set(0, edited);
        draft.courses.remove(1);
        draft.courses.add(new Course("과목 D", "강의실 3", "수", "13:00", "14:00"));
        assertTrue(RecognitionReview.canConfirm(RecognitionDrafts.check(draft)));
        assertNothingSaved();

        save(recorded, draft);
        assertEquals(Arrays.asList("과목 C", "과목 D"), storedNames());
    }

    @Test
    public void e3_leavingReview_discardsEdits_andSavesNothing() {
        recognize(response(course("과목 A", 1, 540, 630)));
        TimetableDraft abandoned = RecognitionDrafts.toDraft(controller.takeRecognition());
        abandoned.courses.get(0).setName("과목 Z");
        abandoned.courses.add(new Course("과목 Y", "강의실 2", "수", "10:00", "11:00"));
        controller.onReviewFinished(); // 저장하지 않고 검수 화면을 떠남
        assertNothingSaved();

        // 같은 선택으로 다시 열면 원래 인식 결과에서 시작한다.
        assertEquals(TimetableUploadController.AnalyzeResult.OPEN_REVIEW, controller.analyze());
        TimetableDraft reopened = RecognitionDrafts.toDraft(controller.takeRecognition());
        assertEquals(1, reopened.courses.size());
        assertEquals("과목 A", reopened.courses.get(0).getName());
        assertEquals(1, recognitions);

        controller.clear(); // 업로드 화면도 떠남
        assertNull(controller.takeRecognition());
        assertNothingSaved();
    }

    // ── E4. 인식 실패 뒤 수동 등록 ─────────────────────────────

    /** 업로드 화면의 "직접 입력하기" 조건(표시 + 작업 중 아님)을 보고, 수동 입력 draft 로 저장까지 한다. */
    private void assertManualRegistrationWorks(String label, Reason reason) {
        assertEquals(label, reason, last().recognitionFailure.getReason());
        assertNull(label, controller.takeRecognition()); // 검수로 넘어가지 않는다
        assertTrue(label, RecognitionMessages.offersManualInput(last().recognitionFailure));
        assertFalse(label, last().isBusy());
        assertNothingSaved();

        TimetableDraft manual = manualDraft("수동 과목");
        assertEquals(label, Collections.singletonList("confirm:1"), pressNext(manual));
        assertNothingSaved();
        save(recorded, manual);
        assertEquals(label, Collections.singletonList("수동 과목"), storedNames());
    }

    @Test
    public void e4_everyFailureReason_stillAllowsManualRegistration() {
        for (Reason reason : Reason.values()) {
            setUp();
            repoCalls.clear();
            recognize(RecognitionFailure.of(reason));
            assertManualRegistrationWorks(reason.name(), reason);
        }
    }

    @Test
    public void e4_brokenResponses_becomeInvalidOutput_andStillAllowManualRegistration() {
        Map<String, Object> noDay = course("과목 A", 1, 540, 630);
        noDay.remove("dayOfWeek");
        Object[] broken = {
                null, "{\"courses\":[", Collections.emptyMap(),
                Collections.singletonMap("data", Collections.singletonMap("courses", "x")),
                response(noDay), response(course("과목 A", 1, 630, 540))
        };
        for (int i = 0; i < broken.length; i++) {
            setUp();
            repoCalls.clear();
            recognize(broken[i]);
            assertManualRegistrationWorks("broken[" + i + "]", Reason.AI_INVALID_OUTPUT);
        }
    }

    @Test
    public void e4_emptyResult_cannotBeConfirmed_butCoursesCanBeAddedByHand() {
        // 빈 결과는 실패가 아니라 빈 검수 화면으로 간다. 업로드 화면의 "직접 입력하기"는 나오지 않는다.
        recognize(response());
        assertNull(last().recognitionFailure);
        TimetableDraft draft = RecognitionDrafts.toDraft(controller.takeRecognition());
        assertTrue(draft.courses.isEmpty());
        assertFalse(RecognitionReview.canConfirm(RecognitionDrafts.check(draft)));
        assertNothingSaved();

        draft.courses.add(new Course("수동 과목", "강의실 1", "월", "09:00", "10:00"));
        assertTrue(RecognitionReview.canConfirm(RecognitionDrafts.check(draft)));
        assertEquals(Collections.singletonList("confirm:1"), pressNext(draft));
        assertNothingSaved();
        save(recorded, draft);
        assertEquals(Collections.singletonList("수동 과목"), storedNames());
    }

    // ── E5. 일부만 추출 ────────────────────────────────────────

    @Test
    public void e5_partialResult_reportsDroppedCount_andWaitsForUser() {
        Map<String, Object> noStart = course("과목 B", 2, 540, 630);
        noStart.remove("startMinute");
        recognize(response(course("과목 A", 1, 540, 630), noStart, course("과목 C", 3, 630, 540)));

        RecognitionResult result = controller.takeRecognition();
        assertEquals(1, result.courses.size());
        assertEquals(2, result.droppedCount); // 검수 화면이 "읽지 못한 수업 N개"로 안내하는 값
        TimetableDraft draft = RecognitionDrafts.toDraft(result);
        assertNothingSaved();
        assertEquals(Collections.singletonList("confirm:1"), pressNext(draft));
        assertNothingSaved();

        // 빠진 수업을 직접 추가한 뒤에만 저장한다.
        draft.courses.add(new Course("과목 B", "강의실 2", "화", "09:00", "10:30"));
        assertTrue(RecognitionReview.canConfirm(RecognitionDrafts.check(draft)));
        save(recorded, draft);
        assertEquals(Arrays.asList("과목 A", "과목 B"), storedNames());
    }
}
