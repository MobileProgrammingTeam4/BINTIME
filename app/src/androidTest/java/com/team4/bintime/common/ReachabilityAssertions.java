package com.team4.bintime.common;

import android.graphics.Rect;
import android.view.View;

import static org.junit.Assert.assertTrue;

/** Main-thread assertion: scroll immediately, then check clipping and the visible window. */
public final class ReachabilityAssertions {
    private ReachabilityAssertions() {}

    public static void assertReachable(View view) {
        assertTrue("뷰가 표시되어야 한다", view != null && view.isShown());
        String name = view.getResources().getResourceEntryName(view.getId());
        assertTrue("크기 없음: " + name, view.getWidth() > 0 && view.getHeight() > 0);
        view.requestRectangleOnScreen(new Rect(0, 0, view.getWidth(), view.getHeight()), true);
        assertFullyVisible(view);
    }

    public static void assertFullyVisible(View view) {
        assertTrue("뷰가 표시되어야 한다", view != null && view.isShown());
        String name = view.getResources().getResourceEntryName(view.getId());
        assertTrue("크기 없음: " + name, view.getWidth() > 0 && view.getHeight() > 0);
        Rect visible = new Rect();
        boolean any = view.getGlobalVisibleRect(visible);
        assertTrue("뷰 잘림: " + name,
                any && visible.width() == view.getWidth() && visible.height() == view.getHeight());
        Rect window = new Rect();
        view.getWindowVisibleDisplayFrame(window);
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        assertTrue("창 밖: " + name, window.contains(new Rect(location[0], location[1],
                location[0] + view.getWidth(), location[1] + view.getHeight())));
    }
}
