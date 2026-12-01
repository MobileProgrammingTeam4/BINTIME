package com.team4.bintime.common;

import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.team4.bintime.R;

/** 기존 view_time_overlap의 Figma Type=Compact(27:1875) 표현. 이유가 있으면 상세형, 없으면 간략형으로 표시하고 재바인딩 시 복원한다. */
public final class TimeMatchViews {
    private TimeMatchViews() {}
    public static void bind(View timeMatch, String time, String duration, java.util.List<String> values) {
        java.util.List<String> reasons = com.team4.bintime.matching.MatchReasonCache.clean(values);
        TextView reasonView = timeMatch.findViewById(R.id.reasons);
        reasonView.setText(String.join("\n", reasons));
        if (reasons.isEmpty()) { bindCompact(timeMatch, time, duration); return; }
        timeMatch.findViewById(R.id.timeOverlapDivider).setVisibility(View.VISIBLE);
        reasonView.setVisibility(View.VISIBLE);
        TextView timeView = timeMatch.findViewById(R.id.time);
        TextView durationView = timeMatch.findViewById(R.id.duration);
        timeView.setText(time); durationView.setText(duration);
        LinearLayout.LayoutParams timeParams = (LinearLayout.LayoutParams) timeView.getLayoutParams();
        timeParams.width = LinearLayout.LayoutParams.WRAP_CONTENT; timeParams.weight = 0;
        timeParams.setMarginStart(ChipViews.dp(timeMatch.getContext(), 8));
        timeView.setLayoutParams(timeParams);
        LinearLayout.LayoutParams durationParams = (LinearLayout.LayoutParams) durationView.getLayoutParams();
        durationParams.width = LinearLayout.LayoutParams.WRAP_CONTENT; durationParams.weight = 0;
        durationView.setLayoutParams(durationParams);
        durationView.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
    }

    public static void bindCompact(View timeMatch, String time, String duration) {
        timeMatch.findViewById(R.id.timeOverlapDivider).setVisibility(View.GONE);
        timeMatch.findViewById(R.id.reasons).setVisibility(View.GONE);
        timeMatch.findViewById(R.id.aiPlace).setVisibility(View.GONE);
        TextView timeView = timeMatch.findViewById(R.id.time);
        TextView durationView = timeMatch.findViewById(R.id.duration);
        timeView.setText(time); durationView.setText(duration);
        LinearLayout.LayoutParams timeParams = (LinearLayout.LayoutParams) timeView.getLayoutParams();
        timeParams.width = 0; timeParams.weight = 1; timeParams.setMarginStart(ChipViews.dp(timeMatch.getContext(), 12));
        timeView.setLayoutParams(timeParams);
        LinearLayout.LayoutParams durationParams = (LinearLayout.LayoutParams) durationView.getLayoutParams();
        durationParams.width = 0; durationParams.weight = 1;
        durationView.setLayoutParams(durationParams); durationView.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
    }
}
