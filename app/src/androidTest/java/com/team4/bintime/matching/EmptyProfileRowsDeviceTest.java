package com.team4.bintime.matching;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.team4.bintime.R;
import com.team4.bintime.auth.AuthRepositories;
import com.team4.bintime.model.MatchCandidate;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * BT-055 · #164 팀 합의: 자기소개·관심 태그가 없는 계정(기존 가입자 포함)은 매칭 카드·프로필 상세에서
 * 빈 줄 대신 그 줄을 숨긴다. 내용이 있으면 그대로 보인다. Mock 전용(운영 영향 없음).
 */
@RunWith(AndroidJUnit4.class)
public class EmptyProfileRowsDeviceTest {

    private Context context;

    @Before public void mockOnly() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertFalse(AuthRepositories.isFirebaseEnabled(context));
    }

    @After public void clear() {
        MatchSearchRepositories.remember(Collections.emptyList());
    }

    private static MatchCandidate candidate(String uid, String intro, List<String> tags) {
        return new MatchCandidate(uid, "빈프로필", "컴퓨터공학과", 3, "여성", 80, "",
                "14:00", "15:30", "스터디", tags, Collections.emptyList(), intro);
    }

    @Test public void emptyIntroAndTagsAreHiddenOnCardAndDetail() {
        MatchCandidate empty = candidate("empty-profile", "  ", Collections.emptyList());
        MatchCandidate filled = candidate("filled-profile", "같이 공부해요", Arrays.asList("#카페"));
        MatchSearchRepositories.remember(Arrays.asList(empty, filled));

        try (ActivityScenario<ProfileDetailActivity> s = ActivityScenario.launch(
                ProfileDetailActivity.intent(context, empty.uid, Collections.emptyList()))) {
            s.onActivity(a -> {
                // 매칭 카드: 소개 줄은 숨기고, 목적 칩은 항상 있으므로 태그 줄은 남는다.
                MatchingAdapter adapter = new MatchingAdapter();
                adapter.submit(Arrays.asList(empty, filled), Collections.emptySet());
                FrameLayout parent = new FrameLayout(a);
                MatchingAdapter.Holder emptyCard = adapter.onCreateViewHolder(parent, 0);
                adapter.onBindViewHolder(emptyCard, 0);
                assertEquals(View.GONE, emptyCard.intro.getVisibility());
                assertEquals(1, ((LinearLayout) emptyCard.tagRow).getChildCount());
                MatchingAdapter.Holder filledCard = adapter.onCreateViewHolder(parent, 0);
                adapter.onBindViewHolder(filledCard, 1);
                assertEquals(View.VISIBLE, filledCard.intro.getVisibility());
                assertEquals("같이 공부해요", filledCard.intro.getText().toString());

                // 프로필 상세: 소개 칸, 선호태그 제목과 칩 줄을 숨긴다.
                assertEquals(View.GONE, a.findViewById(R.id.intro).getVisibility());
                assertEquals(View.GONE, a.findViewById(R.id.tagsLabel).getVisibility());
                assertEquals(View.GONE, a.findViewById(R.id.tags).getVisibility());
            });
        }

        try (ActivityScenario<ProfileDetailActivity> s = ActivityScenario.launch(
                ProfileDetailActivity.intent(context, filled.uid, Collections.emptyList()))) {
            s.onActivity(a -> {
                assertEquals(View.VISIBLE, a.findViewById(R.id.intro).getVisibility());
                assertEquals(View.VISIBLE, a.findViewById(R.id.tagsLabel).getVisibility());
                assertEquals(View.VISIBLE, a.findViewById(R.id.tags).getVisibility());
            });
        }
    }
}
