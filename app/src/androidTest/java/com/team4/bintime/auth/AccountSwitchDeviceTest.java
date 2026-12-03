package com.team4.bintime.auth;

import android.app.Instrumentation;
import android.content.Context;
import android.graphics.Bitmap;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.android.gms.tasks.Tasks;
import com.google.firebase.FirebaseApp;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.FirebaseFirestoreSettings;
import com.google.firebase.functions.FirebaseFunctions;
import com.team4.bintime.BinTimeTestRunner;
import com.team4.bintime.FirebaseEmulatorTest;
import com.team4.bintime.MainActivity;
import com.team4.bintime.R;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * BT-054 인증·재접속 회귀. 앱의 {@link FirebaseAuthRepository} 를 로컬 Auth 에뮬레이터(demo-bintime)에 붙여
 * 이메일 링크 계약과, 계정 A 로그아웃 → 계정 B 로그인 뒤 B 의 정보만 보이는지 확인한다.
 * 운영 프로젝트·실제 메일함을 쓰지 않는다. 링크는 에뮬레이터의 oobCodes 목록에서 꺼낸다.
 * 실행: docs/DEVICE-TESTS.md (auth,firestore,functions 에뮬레이터를 먼저 켠다).
 */
@FirebaseEmulatorTest
@RunWith(AndroidJUnit4.class)
public class AccountSwitchDeviceTest {
    private static final String PROJECT = BinTimeTestRunner.EMULATOR_PROJECT;
    /** AVD 는 10.0.2.2. 실제 폰은 adb reverse 뒤 -e firebaseHost 127.0.0.1 로 실행한다(docs/BT-054.md §4). */
    private String host;

    private static String hostArgument() {
        String host = InstrumentationRegistry.getArguments().getString("firebaseHost", "10.0.2.2");
        // 로컬 에뮬레이터 주소만 허용한다(운영·외부 주소로 보내지 않는다).
        if (!host.equals("10.0.2.2") && !host.equals("127.0.0.1") && !host.equals("localhost")) {
            throw new IllegalArgumentException("local emulator host only");
        }
        return host;
    }

    private Context context;
    private FirebaseAuth auth;
    private FirebaseFirestore db;
    private AuthRepository repo;
    /** 테스트마다 새 이메일을 써서 이전 실행의 계정·링크와 섞이지 않게 한다. */
    private final String run = UUID.randomUUID().toString().substring(0, 8);

    @Before public void localOnly() throws Exception {
        host = hostArgument(); // 러너가 인자를 등록한 뒤에 읽는다.
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        BinTimeTestRunner.requireEmulatorMode();
        assertEquals(PROJECT, FirebaseApp.getInstance().getOptions().getProjectId());
        if (android.os.Build.VERSION.SDK_INT >= 33) InstrumentationRegistry.getInstrumentation().getUiAutomation()
                .grantRuntimePermission(context.getPackageName(), android.Manifest.permission.POST_NOTIFICATIONS);
        auth = FirebaseAuth.getInstance(); auth.useEmulator(host, 9099); auth.signOut();
        db = FirebaseFirestore.getInstance();
        db.setFirestoreSettings(new FirebaseFirestoreSettings.Builder().setHost(host + ":8080")
                .setSslEnabled(false).setPersistenceEnabled(false).build());
        FirebaseFunctions.getInstance("asia-northeast3").useEmulator(host, 5001);
        repo = AuthRepositories.get(context);
        assertTrue("Firebase 저장소로 시작해야 한다", repo instanceof FirebaseAuthRepository);
    }

    @Test public void emailLinkContract() throws Exception {
        String email = "bt054-link-" + run + "@kookmin.ac.kr";

        // 대학 도메인이 아니면 링크를 보내지 않는다.
        assertEquals(AuthRepository.Failure.INVALID_EMAIL, send("bt054-" + run + "@gmail.com").failure);

        // 유효한 링크: 로그인되고, 이메일 확인 상태다.
        assertNull(send(email).failure);
        String link = latestLink(email);
        Result first = verify(email, link);
        assertNull(first.failure);
        assertEquals(first.value, auth.getCurrentUser().getUid());
        assertTrue(auth.getCurrentUser().isEmailVerified());
        auth.signOut();

        // 같은 링크 재사용 → 잘못되었거나 이미 사용된 링크.
        assertEquals(AuthRepository.Failure.INVALID_LINK, verify(email, link).failure);
        assertNull(auth.getCurrentUser());

        // 링크를 받은 이메일과 다른 이메일로 열면 거부된다.
        assertNull(send(email).failure);
        String second = latestLink(email);
        assertEquals(AuthRepository.Failure.EMAIL_MISMATCH,
                verify("bt054-other-" + run + "@kookmin.ac.kr", second).failure);
        assertNull(auth.getCurrentUser());

        // 링크가 아닌 주소는 서버에 보내기 전에 거부한다.
        assertEquals(AuthRepository.Failure.INVALID_LINK, verify(email, "https://example.com/not-a-link").failure);

        // 같은 이메일로 다시 로그인하면 같은 계정(검증된 이메일당 한 계정). 대소문자는 구분하지 않는다.
        Result again = verify(email.toUpperCase(java.util.Locale.ROOT), second);
        assertNull(again.failure);
        assertEquals(first.value, again.value);
        auth.signOut();
    }

    @Test public void reloginShowsOnlyTheCurrentAccount() throws Exception {
        String a = signInWithLink("bt054-a-" + run + "@kookmin.ac.kr");
        seedProfile(a, "계정에이");
        String requestId = "0054" + run + "0".repeat(52); // 64자 16진수 형식
        seedRequest(requestId, a);
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            waitUntil(() -> {
                final boolean[] ready = {false};
                scenario.onActivity(m -> ready[0] = m.requests().find(requestId) != null);
                return ready[0];
            }, "계정 A 의 보낸 요청이 보여야 한다");
            scenario.onActivity(m -> m.selectTab(R.id.nav_my));
            waitForName(scenario, "계정에이");
            capture("01-account-a");
            // 마이페이지 로그아웃과 같은 경로(캐시 정리 → 로그아웃 → 온보딩).
            scenario.onActivity(SessionGuard::signOutByUser);
            waitUntil(() -> auth.getCurrentUser() == null, "로그아웃되어야 한다");
        }

        String b = signInWithLink("bt054-b-" + run + "@kookmin.ac.kr");
        assertNotEquals(a, b);
        seedProfile(b, "계정비");
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(m -> m.selectTab(R.id.nav_my));
            waitForName(scenario, "계정비");
            Thread.sleep(1500); // A 의 늦은 콜백이 있었다면 이 사이에 덮어쓴다.
            scenario.onActivity(m -> {
                assertEquals("계정비", ((TextView) m.findViewById(R.id.tvMyName)).getText().toString());
                assertEquals(b, repo.getCurrentUid());
                assertNull("이전 계정의 요청 카드가 남으면 안 된다", m.requests().find(requestId));
            });
            capture("02-account-b");
        }
        auth.signOut();
    }

    // ── 도우미 ────────────────────────────────────────────────

    private static final class Result {
        final String value; final AuthRepository.Failure failure;
        Result(String value, AuthRepository.Failure failure) { this.value = value; this.failure = failure; }
    }

    private interface Starter { void start(AuthRepository.Callback<Object> callback); }

    private Result send(String email) throws Exception {
        return call(cb -> repo.sendSignInLink(email, cast(cb)));
    }

    private Result verify(String email, String link) throws Exception {
        return call(cb -> repo.verifySignInLink(email, link, cast(cb)));
    }

    @SuppressWarnings("unchecked")
    private static <T> AuthRepository.Callback<T> cast(AuthRepository.Callback<Object> cb) {
        return (AuthRepository.Callback<T>) (AuthRepository.Callback<?>) cb;
    }

    private String signInWithLink(String email) throws Exception {
        assertNull(send(email).failure);
        Result result = verify(email, latestLink(email));
        assertNull("링크 로그인 실패: " + result.failure, result.failure);
        return result.value;
    }

    /** 저장소 콜백은 메인 스레드로 온다. 메인에서 시작하고 테스트 스레드에서 기다린다. */
    private Result call(Starter starter) throws Exception {
        AtomicReference<Result> out = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        AuthRepository.Callback<Object> callback = new AuthRepository.Callback<Object>() {
            @Override public void onSuccess(Object value) {
                out.set(new Result(value == null ? null : String.valueOf(value), null)); done.countDown();
            }
            @Override public void onError(String message) { onFailure(AuthRepository.Failure.UNKNOWN, message); }
            @Override public void onFailure(AuthRepository.Failure failure, String message) {
                out.set(new Result(null, failure)); done.countDown();
            }
        };
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> starter.start(callback));
        assertTrue("인증 응답이 없다", done.await(25, TimeUnit.SECONDS));
        return out.get();
    }

    /** 에뮬레이터가 "보낸" 로그인 링크 중 이 이메일의 마지막 것. */
    private String latestLink(String email) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL("http://" + host + ":9099/emulator/v1/projects/"
                + PROJECT + "/oobCodes").openConnection();
        try (InputStream in = conn.getInputStream()) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) bytes.write(buf, 0, n);
            JSONArray codes = new JSONObject(bytes.toString("UTF-8")).getJSONArray("oobCodes");
            String link = null;
            for (int i = 0; i < codes.length(); i++) {
                JSONObject code = codes.getJSONObject(i);
                if (email.equalsIgnoreCase(code.optString("email")) && "EMAIL_SIGNIN".equals(code.optString("requestType"))) {
                    link = code.getString("oobLink");
                }
            }
            assertNotNull("에뮬레이터에 로그인 링크가 없다: " + email, link);
            return link;
        } finally { conn.disconnect(); }
    }

    private static JSONObject text(String s) throws Exception { return new JSONObject().put("stringValue", s); }

    /** 규칙을 거치지 않는 에뮬레이터 owner 토큰으로 합성 문서를 넣는다(로컬 에뮬레이터에만 보냄). */
    private void seed(String path, JSONObject fields) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL("http://" + host + ":8080/v1/projects/" + PROJECT
                + "/databases/(default)/documents/" + path).openConnection();
        conn.setRequestMethod("PATCH"); conn.setRequestProperty("Authorization", "Bearer owner");
        conn.setRequestProperty("Content-Type", "application/json"); conn.setDoOutput(true);
        conn.getOutputStream().write(new JSONObject().put("fields", fields).toString().getBytes(StandardCharsets.UTF_8));
        assertEquals(200, conn.getResponseCode()); conn.disconnect();
    }

    private void seedProfile(String uid, String nickname) throws Exception {
        seed("users/" + uid, new JSONObject().put("uid", text(uid)).put("nickname", text(nickname))
                .put("department", text("컴퓨터공학과")).put("grade", text("3학년")).put("gender", text("비공개"))
                .put("bio", text(nickname + " 소개")).put("profileCompleted", new JSONObject().put("booleanValue", true)));
    }

    private void seedRequest(String id, String fromUid) throws Exception {
        String date = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).plusDays(1).toString();
        seed("matchRequests/" + id, new JSONObject().put("fromUid", text(fromUid)).put("toUid", text("bt054-partner"))
                .put("candidateId", text("bt054-partner")).put("status", text("PENDING")).put("purpose", text("스터디"))
                .put("meetingDate", text(date)).put("dayOfWeek", number(3)).put("startMinute", number(600))
                .put("endMinute", number(690)).put("overlapMinutes", number(90))
                .put("createdAt", new JSONObject().put("timestampValue", "2026-11-30T00:00:00Z")));
    }

    private static JSONObject number(int n) throws Exception {
        return new JSONObject().put("integerValue", String.valueOf(n));
    }

    private interface Check { boolean ok() throws Exception; }

    private static void waitUntil(Check check, String message) throws Exception {
        for (int i = 0; i < 100; i++) { if (check.ok()) return; Thread.sleep(200); }
        fail(message);
    }

    private static void waitForName(ActivityScenario<MainActivity> scenario, String name) throws Exception {
        waitUntil(() -> {
            final String[] shown = {null};
            scenario.onActivity(m -> {
                TextView view = m.findViewById(R.id.tvMyName);
                shown[0] = view == null ? null : view.getText().toString();
            });
            return name.equals(shown[0]);
        }, "마이페이지 닉네임이 " + name + " 이어야 한다");
    }

    private void capture(String name) throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.waitForIdleSync();
        Bitmap image = instrumentation.getUiAutomation().takeScreenshot();
        File dir = new File(context.getExternalFilesDir(null), "bt054-qa");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        try (FileOutputStream out = new FileOutputStream(new File(dir, name + ".png"))) {
            image.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        image.recycle();
    }
}
