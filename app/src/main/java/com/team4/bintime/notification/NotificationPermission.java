package com.team4.bintime.notification;

import android.Manifest;
import android.app.Activity;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import androidx.fragment.app.FragmentActivity;
import com.team4.bintime.auth.AuthRepositories;
import com.team4.bintime.R;
import com.team4.bintime.common.ConfirmDialog;

/** OS permission belongs to this installation; remote notification preferences remain per UID. */
public final class NotificationPermission {
    static final String EXPLANATION = "notificationPermissionExplanation";
    private NotificationPermission() {}

    public static void requestOnce(Activity activity) {
        if (!(activity instanceof FragmentActivity) || activity.isFinishing() || activity.isDestroyed()) return;
        FragmentActivity host = (FragmentActivity) activity;
        // 회전으로 복원된 안내도 결과를 받을 수 있도록 매번 연결한다.
        host.getSupportFragmentManager().setFragmentResultListener(EXPLANATION, host,
                (key, result) -> requestSystemPermission(host));
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                || !AuthRepositories.isFirebaseEnabled(activity) || !AuthRepositories.get(activity).isSignedIn()
                || activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return;
        SharedPreferences permission = activity.getSharedPreferences("notificationPermission", Activity.MODE_PRIVATE);
        if (permission.getBoolean("asked", false) || permission.getBoolean("explained", false)) return;
        showExplanation(host);
    }

    static void showExplanation(FragmentActivity host) {
        if (host.isFinishing() || host.isDestroyed() || host.getSupportFragmentManager().isStateSaved()
                || host.getSupportFragmentManager().findFragmentByTag(EXPLANATION) != null) return;
        ConfirmDialog.show(host.getSupportFragmentManager(), EXPLANATION,
                host.getString(R.string.notification_permission_title),
                host.getString(R.string.notification_permission_message),
                host.getString(R.string.notification_permission_allow),
                host.getString(R.string.notification_permission_later));
        // ‘나중에’·뒤로·바깥 터치도 존중하며 다음 로그인마다 안내를 반복하지 않는다.
        host.getSharedPreferences("notificationPermission", Activity.MODE_PRIVATE).edit().putBoolean("explained", true).apply();
    }

    private static void requestSystemPermission(FragmentActivity activity) {
        if (Build.VERSION.SDK_INT < 33 || activity.isFinishing() || activity.isDestroyed()
                || !AuthRepositories.isFirebaseEnabled(activity) || !AuthRepositories.get(activity).isSignedIn()
                || activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return;
        SharedPreferences permission = activity.getSharedPreferences("notificationPermission", Activity.MODE_PRIVATE);
        if (permission.getBoolean("asked", false)) return;
        permission.edit().putBoolean("asked", true).apply();
        activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 390);
    }
}
