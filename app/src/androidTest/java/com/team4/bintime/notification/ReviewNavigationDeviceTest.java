package com.team4.bintime.notification;

import android.app.Activity;
import android.app.NotificationManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.graphics.Bitmap;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;

import com.google.android.gms.tasks.Tasks;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.messaging.RemoteMessage;
import com.team4.bintime.FirebaseEmulatorTest;
import com.team4.bintime.MainActivity;
import com.team4.bintime.R;
import com.team4.bintime.request.RequestRepository;
import com.team4.bintime.review.ReviewDetailActivity;
import com.team4.bintime.review.ReviewWriteActivity;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static com.team4.bintime.notification.NotificationInboxDeviceTest.text;
import static org.junit.Assert.*;

/** #148: demo-bintime의 실제 Rules/Callable/화면 연결. FCM 수신은 합성 콜백이며 운영 전송은 하지 않는다. */
@FirebaseEmulatorTest
@RunWith(AndroidJUnit4.class)
public class ReviewNavigationDeviceTest {
    private final NotificationInboxDeviceTest local = new NotificationInboxDeviceTest();
    private final String first = id('1'), second = id('2'), notification = id('3');
    private static final String PARTNER = "review-navigation-partner";
    private ActivityScenario<MainActivity> scenario;
    private MainActivity main;
    private Intent initialIntent;

    @Before public void verifiedLocalAccount() throws Exception {
        local.localOnly();
        FirebaseAuth auth = FirebaseAuth.getInstance();
        local.uid = Tasks.await(auth.createUserWithEmailAndPassword("review-" + UUID.randomUUID() + "@kookmin.ac.kr",
                "local-emulator-only"), 20, TimeUnit.SECONDS).getUser().getUid();
        // owner는 로컬 Auth 에뮬레이터에서만 사용하는 관리자 표식이다.
        HttpURLConnection connection = (HttpURLConnection) new URL(
                "http://10.0.2.2:9099/identitytoolkit.googleapis.com/v1/accounts:update?key=local-emulator-only").openConnection();
        connection.setConnectTimeout(10_000); connection.setReadTimeout(10_000);
        connection.setRequestMethod("POST"); connection.setRequestProperty("Authorization", "Bearer owner");
        connection.setRequestProperty("Content-Type", "application/json"); connection.setDoOutput(true);
        try {
            connection.getOutputStream().write(new JSONObject().put("localId", local.uid).put("emailVerified", true)
                    .toString().getBytes(StandardCharsets.UTF_8));
            assertEquals(200, connection.getResponseCode());
        } finally { connection.disconnect(); }
        Tasks.await(auth.getCurrentUser().reload(), 15, TimeUnit.SECONDS);
        Tasks.await(auth.getCurrentUser().getIdToken(true), 15, TimeUnit.SECONDS);
        assertTrue(auth.getCurrentUser().isEmailVerified());
        local.seed("users/" + local.uid, new JSONObject().put("nickname", text("후기 연결 검증")));
        local.seed("matchSettings/" + local.uid, new JSONObject().put("isMatching", bool(false)));
        local.seed("notificationSettings/" + local.uid, new JSONObject().put("popup", bool(false)));
        local.seed("publicProfiles/" + PARTNER, new JSONObject().put("nickname", text("검증 상대"))
                .put("department", text("컴퓨터공학과")).put("grade", text("3학년")).put("gender", text("여성")));
    }

    @After public void closeScreens() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            // PendingIntent가 MainActivity의 intent를 바꾸면 ActivityScenario가 종료 이벤트를 식별하지 못한다.
            if (main != null && !main.isDestroyed()) main.setIntent(initialIntent);
            for (Activity activity : new ArrayList<>(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED))) {
                if (activity instanceof ReviewWriteActivity || activity instanceof ReviewDetailActivity) activity.finish();
            }
        });
        if (scenario != null) scenario.close();
        local.context.getSystemService(NotificationManager.class).cancelAll();
    }

    @Test public void completedCardOpensWriteWithoutChatAndKeepsItsPartnerAndTime() throws Exception {
        match(first, 600, null, false);
        launch();
        scenario.onActivity(a -> a.openRequestTab(RequestRepository.Tab.COMPLETED));
        waitFor(() -> {
            final boolean[] ready = {false};
            scenario.onActivity(a -> ready[0] = a.findViewById(R.id.requestCards) != null
                    && ((LinearLayout) a.findViewById(R.id.requestCards)).getChildCount() == 1
                    && "검증 상대".contentEquals(((TextView) a.findViewById(R.id.requestName)).getText()));
            return ready[0];
        });
        scenario.onActivity(a -> {
            assertEquals(RequestRepository.MatchStatus.ENDED, a.requests().find(first).matchStatus());
            TextView button = a.findViewById(R.id.requestSecondary);
            assertEquals(a.getString(R.string.request_review), button.getText().toString());
            button.performClick();
        });
        Activity review = awaitReview(ReviewWriteActivity.class, first);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            assertEquals("검증 상대", ((TextView) review.findViewById(R.id.partnerName)).getText().toString());
            assertTrue(((TextView) review.findViewById(R.id.partnerTime)).getText().toString().contains("10:00 ~ 11:30"));
        });
        screenshot("01-completed-write");
    }

    @Test public void completedCardOpensDetailAfterAlreadyWritten() throws Exception {
        match(first, 720, null, true);
        launch();
        scenario.onActivity(a -> a.openRequestTab(RequestRepository.Tab.COMPLETED));
        waitFor(() -> {
            final boolean[] ready = {false};
            scenario.onActivity(a -> ready[0] = a.findViewById(R.id.requestSecondary) != null
                    && a.requests().find(first) != null && a.requests().find(first).matchStatus() == RequestRepository.MatchStatus.ENDED);
            return ready[0];
        });
        scenario.onActivity(a -> a.findViewById(R.id.requestSecondary).performClick());
        awaitReview(ReviewDetailActivity.class, first);
    }

    @Test public void inboxReviewReceivedOpensOnlySelectedMatchInSharedRoom() throws Exception {
        match(first, 600, "shared-review-room", false);
        match(second, 840, "shared-review-room", true);
        notice("reviewReceived", second);
        launch();
        scenario.onActivity(MainActivity::openNotifications);
        waitFor(() -> {
            final boolean[] ready = {false};
            scenario.onActivity(a -> ready[0] = notificationRow(a) != null);
            return ready[0];
        });
        scenario.onActivity(a -> notificationRow(a).performClick());
        awaitReview(ReviewDetailActivity.class, second);
        assertRead();
        screenshot("02-inbox-selected-detail");
    }

    @Test public void syntheticPushTapOpensUnwrittenReviewWithoutChat() throws Exception {
        match(first, 600, null, false);
        notice("reviewWrite", first);
        launch();
        RemoteMessage message = new RemoteMessage.Builder("local-test").addData("recipientUid", local.uid)
                .addData("notificationId", notification).addData("title", "후기 진입 검증").build();
        // 실제 수신/토큰 발급 없이 기존 final 서비스의 콜백과 Android PendingIntent를 실행한다.
        BinTimeMessagingService service = new BinTimeMessagingService();
        java.lang.reflect.Method attach = ContextWrapper.class.getDeclaredMethod("attachBaseContext", Context.class);
        attach.setAccessible(true);
        attach.invoke(service, local.context);
        try { service.onMessageReceived(message); }
        finally { service.onDestroy(); }
        NotificationManager manager = local.context.getSystemService(NotificationManager.class);
        assertTrue(manager.areNotificationsEnabled());
        waitFor(() -> manager.getActiveNotifications().length > 0);
        assertEquals(1, manager.getActiveNotifications().length);
        assertEquals(notification, manager.getActiveNotifications()[0].getTag());
        manager.getActiveNotifications()[0].getNotification().contentIntent.send();
        awaitReview(ReviewWriteActivity.class, first);
        assertRead();
        screenshot("03-local-push-write");
    }

    private void launch() {
        scenario = ActivityScenario.launch(MainActivity.class);
        // 기존 기기 테스트와 동일하게 AVD의 빈 전환 표면을 정상 화면 복귀로 해제한다.
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
        scenario.onActivity(a -> { main = a; initialIntent = a.getIntent(); });
    }

    private void match(String id, int start, String roomId, boolean written) throws Exception {
        JSONObject participants = new JSONObject().put("arrayValue", new JSONObject().put("values",
                new JSONArray().put(text(local.uid)).put(text(PARTNER))));
        JSONObject fields = new JSONObject().put("participantUids", participants).put("requestId", text(id))
                .put("status", text("ENDED")).put("reviewEligible", bool(true)).put("meetingDate", text("2026-11-27"))
                .put("startMinute", number(start)).put("endMinute", number(start + 90));
        if (roomId != null) fields.put("chatRoomId", text(roomId));
        local.seed("matches/" + id, fields);
        local.seed("matchRequests/" + id, new JSONObject().put("fromUid", text(local.uid)).put("toUid", text(PARTNER))
                .put("status", text("ACCEPTED")).put("purpose", text("스터디")).put("meetingDate", text("2026-11-27"))
                .put("startMinute", number(start)).put("endMinute", number(start + 90))
                .put("createdAt", new JSONObject().put("timestampValue", "2026-11-27T00:00:00Z")));
        if (written) local.seed("reviews/" + id + "_" + local.uid, new JSONObject().put("matchId", text(id))
                .put("authorUid", text(local.uid)).put("targetUid", text(PARTNER)).put("satisfaction", text("GOOD"))
                .put("keywords", new JSONObject().put("arrayValue", new JSONObject().put("values", new JSONArray())))
                .put("createdAt", new JSONObject().put("timestampValue", "2026-11-27T03:00:00Z")));
    }

    private void notice(String type, String matchId) throws Exception {
        local.seed("notifications/" + local.uid + "/items/" + notification, new JSONObject().put("type", text(type))
                .put("targetId", text(matchId)).put("title", text("후기 진입 검증"))
                .put("createdAt", new JSONObject().put("timestampValue", "2026-11-27T04:00:00Z"))
                .put("readAt", new JSONObject().put("nullValue", JSONObject.NULL)));
    }

    private android.view.View notificationRow(MainActivity activity) {
        LinearLayout rows = activity.findViewById(R.id.notificationRows);
        if (rows == null) return null;
        for (int i = 0; i < rows.getChildCount(); i++) {
            TextView title = rows.getChildAt(i).findViewById(R.id.notificationTitle);
            if ("후기 진입 검증".contentEquals(title.getText())) return rows.getChildAt(i);
        }
        return null;
    }

    private Activity awaitReview(Class<? extends Activity> expected, String matchId) throws Exception {
        Activity[] found = {null};
        waitFor(() -> {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                for (Activity activity : ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)) {
                    if (expected.isInstance(activity)) {
                        assertEquals(matchId, activity.getIntent().getStringExtra("matchId"));
                        found[0] = activity;
                    }
                }
            });
            return found[0] != null;
        });
        waitFor(() -> {
            final boolean[] focused = {false};
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    focused[0] = found[0].getWindow().getDecorView().hasWindowFocus());
            return focused[0];
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(700); // Activity RESUMED는 첫 프레임 표시보다 먼저 올 수 있다.
        return found[0];
    }

    private void assertRead() throws Exception {
        assertNotNull(Tasks.await(local.db.document("notifications/" + local.uid + "/items/" + notification).get(),
                10, TimeUnit.SECONDS).getTimestamp("readAt"));
    }

    private static void waitFor(BooleanSupplier condition) throws Exception {
        for (int i = 0; i < 80; i++) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(250);
        }
        fail("후기 진입 응답을 기다렸지만 화면이 열리지 않았습니다.");
    }

    private void screenshot(String name) throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Bitmap bitmap = null;
        for (int attempt = 0; attempt < 12; attempt++) {
            bitmap = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
            assertNotNull(bitmap);
            int visible = 0;
            for (int x = 1; x <= 3; x++) for (int y = 1; y <= 3; y++) {
                int pixel = bitmap.getPixel(bitmap.getWidth() * x / 4, bitmap.getHeight() * y / 4);
                if (android.graphics.Color.red(pixel) > 180 && android.graphics.Color.green(pixel) > 180
                        && android.graphics.Color.blue(pixel) > 180) visible++;
            }
            if (visible >= 3) break;
            bitmap.recycle(); bitmap = null; Thread.sleep(500);
        }
        assertNotNull("검은 전환 화면은 화면 증거로 저장하지 않는다", bitmap);
        File directory = new File(local.context.getExternalFilesDir(null), "review-navigation-qa");
        assertTrue(directory.isDirectory() || directory.mkdirs());
        try (FileOutputStream output = new FileOutputStream(new File(directory, name + ".png"))) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output);
        } finally { bitmap.recycle(); }
    }

    private static String id(char digit) { return new String(new char[64]).replace('\0', digit); }
    private static JSONObject number(int value) throws Exception { return new JSONObject().put("integerValue", String.valueOf(value)); }
    private static JSONObject bool(boolean value) throws Exception { return new JSONObject().put("booleanValue", value); }

}
