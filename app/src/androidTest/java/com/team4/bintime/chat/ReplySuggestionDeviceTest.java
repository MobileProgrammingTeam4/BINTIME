package com.team4.bintime.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.team4.bintime.R;
import com.team4.bintime.auth.AuthRepositories;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * BT-060 AI 답장 회귀(Mock 전용). 반짝이 → 칩 3개 → 칩은 입력창에만 들어가고 메시지는 늘지 않는다(자동 전송 없음).
 * 사용자가 직접 보낸 뒤에만 메시지가 생긴다. 실패하면 칩 없이 안내만 하고 입력 중인 글을 지우지 않는다.
 * Mock 모드(FirebaseApp 없음, BinTimeTestRunner)라 운영 호출이 없다.
 */
@RunWith(AndroidJUnit4.class)
public class ReplySuggestionDeviceTest {
    private static final String ACTIVE_ROOM = "match-jimin", ENDED_ROOM = "match-seoyeon";
    private Context context;

    @Before public void mockOnly() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertFalse(AuthRepositories.isFirebaseEnabled(context));
    }

    /** 오케스트레이터 없이 한 프로세스에서 돌려도 다음 테스트가 실패 저장소를 물려받지 않게 되돌린다. */
    @After public void restore() throws Exception {
        setSharedReplyRepository(null);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> MockChatRepository.shared().resetDemoState());
    }

    @Test public void chipFillsInputOnly_andOnlyManualSendAddsMessage() throws Exception {
        try (ActivityScenario<ChatRoomActivity> scenario = ActivityScenario.launch(ChatRoomActivity.intent(context, ACTIVE_ROOM))) {
            showWindow(scenario);
            waitUntil(scenario, "반짝이 버튼 활성", a -> a.findViewById(R.id.chatAiReply).isEnabled());
            int before = messages(ACTIVE_ROOM).size();

            scenario.onActivity(a -> a.findViewById(R.id.chatAiReply).performClick());
            waitUntil(scenario, "칩 3개 표시", a -> chips(a).size() == 3);
            List<String> chips = new ArrayList<>();
            scenario.onActivity(a -> chips.addAll(chips(a)));
            assertEquals("서로 다른 칩 3개", 3, chips.stream().distinct().count());

            String chosen = chips.get(1);
            scenario.onActivity(a -> chipViews(a).get(1).performClick());
            // Mock 응답 지연(600ms)보다 오래 기다려도 메시지가 생기지 않아야 한다.
            Thread.sleep(MockReplySuggestionRepository.DELAY_MILLIS * 2);
            idle();
            scenario.onActivity(a -> assertEquals(chosen, input(a).getText().toString()));
            assertEquals("칩 선택만으로는 전송하지 않는다", before, messages(ACTIVE_ROOM).size());
            assertEquals(0, count(messages(ACTIVE_ROOM), chosen));

            // 사용자가 고친 문장을 직접 보낸다.
            String edited = chosen + " (수정)";
            scenario.onActivity(a -> {
                input(a).setText(edited);
                a.findViewById(R.id.chatSend).performClick();
            });
            waitForMessage(ACTIVE_ROOM, edited);
            assertEquals("직접 보낸 메시지는 한 번만", 1, count(messages(ACTIVE_ROOM), edited));
            assertEquals("칩 원문은 보내지 않았다", 0, count(messages(ACTIVE_ROOM), chosen));
            waitUntil(scenario, "보낸 뒤 입력창 비움", a -> input(a).getText().length() == 0);
        }
    }

    @Test public void endedRoom_showsButtonWithoutChips_andChipsStillOnlyFillInput() throws Exception {
        try (ActivityScenario<ChatRoomActivity> scenario = ActivityScenario.launch(ChatRoomActivity.intent(context, ENDED_ROOM))) {
            showWindow(scenario);
            waitUntil(scenario, "종료 방 반짝이 버튼 활성", a -> a.findViewById(R.id.chatAiReply).isEnabled());
            scenario.onActivity(a -> {
                assertEquals("처음에는 칩 없이 버튼만", View.GONE, a.findViewById(R.id.chatReplyChips).getVisibility());
                assertEquals(View.VISIBLE, a.findViewById(R.id.chatInput).getVisibility());
            });
            int before = messages(ENDED_ROOM).size();
            scenario.onActivity(a -> a.findViewById(R.id.chatAiReply).performClick());
            waitUntil(scenario, "종료 방 칩 3개", a -> chips(a).size() == 3);
            String[] chosen = new String[1];
            scenario.onActivity(a -> { chosen[0] = chips(a).get(0); chipViews(a).get(0).performClick(); });
            Thread.sleep(MockReplySuggestionRepository.DELAY_MILLIS * 2);
            idle();
            scenario.onActivity(a -> assertEquals(chosen[0], input(a).getText().toString()));
            assertEquals("종료 방에서도 칩 선택만으로는 전송하지 않는다", before, messages(ENDED_ROOM).size());
        }
    }

    @Test public void failure_showsNoChips_keepsDraft_andButtonCanRetry() throws Exception {
        setSharedReplyRepository(new MockReplySuggestionRepository(
                (task, delay) -> new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(task, delay), () -> true));
        try (ActivityScenario<ChatRoomActivity> scenario = ActivityScenario.launch(ChatRoomActivity.intent(context, ACTIVE_ROOM))) {
            showWindow(scenario);
            waitUntil(scenario, "반짝이 버튼 활성", a -> a.findViewById(R.id.chatAiReply).isEnabled());
            int before = messages(ACTIVE_ROOM).size();
            scenario.onActivity(a -> {
                input(a).setText("작성 중인 글");
                a.findViewById(R.id.chatAiReply).performClick();
                assertFalse("요청 중에는 버튼을 잠가 중복 호출을 막는다", a.findViewById(R.id.chatAiReply).isEnabled());
            });
            // 실패 응답 뒤 버튼이 다시 켜지면(자동 재시도 없이) 결과를 본다.
            waitUntil(scenario, "실패 뒤 버튼 다시 활성", a -> a.findViewById(R.id.chatAiReply).isEnabled());
            scenario.onActivity(a -> {
                assertEquals(View.GONE, a.findViewById(R.id.chatReplyChips).getVisibility());
                assertTrue(chips(a).isEmpty());
                assertEquals("실패해도 입력 중인 글은 그대로", "작성 중인 글", input(a).getText().toString());
                assertEquals(View.VISIBLE, a.findViewById(R.id.chatAiReply).getVisibility());
            });
            assertEquals(before, messages(ACTIVE_ROOM).size());
        }
    }

    // ---- 도움 함수 ----

    private static EditText input(ChatRoomActivity a) {
        return a.findViewById(R.id.chatInput);
    }

    private static List<View> chipViews(ChatRoomActivity a) {
        LinearLayout row = a.findViewById(R.id.chatReplyChips);
        List<View> out = new ArrayList<>();
        if (row.getVisibility() != View.VISIBLE) return out;
        for (int i = 0; i < row.getChildCount(); i++) out.add(row.getChildAt(i));
        return out;
    }

    private static List<String> chips(ChatRoomActivity a) {
        List<String> out = new ArrayList<>();
        for (View v : chipViews(a)) out.add(((TextView) v).getText().toString());
        return out;
    }

    private static int count(List<ChatMessage> list, String content) {
        int n = 0;
        for (ChatMessage m : list) if (content.equals(m.content)) n++;
        return n;
    }

    /** Mock 저장소의 현재 메시지 목록. 첫 전달이 지연될 수 있어 받을 때까지 기다린다. */
    private static List<ChatMessage> messages(String roomId) throws Exception {
        AtomicReference<List<ChatMessage>> latest = new AtomicReference<>();
        AtomicReference<ChatRepository.Registration> registration = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> registration.set(
                MockChatRepository.shared().observeMessages(roomId, new ChatRepository.Listener<List<ChatMessage>>() {
                    @Override public void onData(List<ChatMessage> data) { latest.set(new ArrayList<>(data)); }
                    @Override public void onError() { }
                })));
        long deadline = android.os.SystemClock.uptimeMillis() + WAIT_TIMEOUT_MILLIS;
        while (latest.get() == null) {
            if (android.os.SystemClock.uptimeMillis() > deadline) throw new AssertionError("메시지 목록을 받지 못함: " + roomId);
            idle();
            Thread.sleep(WAIT_STEP_MILLIS);
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> registration.get().remove());
        List<ChatMessage> result = latest.get();
        assertNotNull(result);
        return result;
    }

    /** 테스트 스레드에서 메시지가 생길 때까지 기다린다(메인 스레드에서 {@link #messages} 를 부르면 교착된다). */
    private static void waitForMessage(String roomId, String content) throws Exception {
        long deadline = android.os.SystemClock.uptimeMillis() + WAIT_TIMEOUT_MILLIS;
        while (count(messages(roomId), content) == 0) {
            if (android.os.SystemClock.uptimeMillis() > deadline) throw new AssertionError("5초 안에 메시지가 없음: " + content);
            Thread.sleep(WAIT_STEP_MILLIS);
        }
    }

    private static void setSharedReplyRepository(MockReplySuggestionRepository repository) throws Exception {
        Field shared = MockReplySuggestionRepository.class.getDeclaredField("shared");
        shared.setAccessible(true);
        shared.set(null, repository);
    }

    private static void showWindow(ActivityScenario<ChatRoomActivity> scenario) throws Exception {
        scenario.moveToState(Lifecycle.State.RESUMED);
        long deadline = android.os.SystemClock.uptimeMillis() + WAIT_TIMEOUT_MILLIS;
        while (scenario.getState() != Lifecycle.State.RESUMED) {
            if (android.os.SystemClock.uptimeMillis() > deadline) throw new AssertionError("5초 안에 RESUMED 가 되지 않음");
            idle();
            Thread.sleep(WAIT_STEP_MILLIS);
        }
    }

    private static void idle() {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private static final long WAIT_TIMEOUT_MILLIS = 5_000, WAIT_STEP_MILLIS = 100;

    /** 조건이 맞을 때까지 100ms 마다 최대 5초 확인한다. 끝내 안 맞으면 무엇을 기다렸는지 알리며 실패한다. */
    private interface Check { boolean test(ChatRoomActivity a) throws Exception; }

    private static void waitUntil(ActivityScenario<ChatRoomActivity> scenario, String what, Check condition) throws Exception {
        long deadline = android.os.SystemClock.uptimeMillis() + WAIT_TIMEOUT_MILLIS;
        while (true) {
            idle();
            boolean[] met = {false};
            Exception[] error = {null};
            scenario.onActivity(a -> {
                try { met[0] = condition.test(a); } catch (Exception e) { error[0] = e; }
            });
            if (error[0] != null) throw error[0];
            if (met[0]) return;
            if (android.os.SystemClock.uptimeMillis() > deadline) throw new AssertionError("5초 안에 확인되지 않음: " + what);
            Thread.sleep(WAIT_STEP_MILLIS);
        }
    }
}
