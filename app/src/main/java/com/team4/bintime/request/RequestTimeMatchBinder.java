package com.team4.bintime.request;

import android.view.View;
import com.team4.bintime.auth.AuthRepositories;
import com.team4.bintime.common.TimeMatchViews;
import com.team4.bintime.matching.MatchReasonCache;
import com.team4.bintime.model.MatchFilter;

/** The time always comes from the request, even when search reasons are available. */
public final class RequestTimeMatchBinder {
    private RequestTimeMatchBinder() {}
    public static void bind(View root, RequestRepository.Item item, boolean mock) {
        TimeMatchViews.bind(root, RequestTabsController.timeLabel(item),
                MatchFilter.formatDuration(item.endMinute - item.startMinute) + " 겹침",
                MatchReasonCache.shared().reasons(AuthRepositories.get(root.getContext()).getCurrentUid(),
                        mock, item, System.currentTimeMillis()));
    }
}
