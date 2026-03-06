package com.lilystudio.wheretosleepinnju;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * 处理流体云通知被用户滑动移除的广播
 * 用于追踪通知 dismiss 事件，避免重复推送
 */
public class NotificationDismissReceiver extends BroadcastReceiver {
    private static final String TAG = "NotifDismissRcvr";

    @Override
    public void onReceive(Context context, Intent intent) {
        String activityId = intent.getStringExtra("activity_id");
        Log.i(TAG, "通知被用户移除: " + activityId);

        // 通知管理器清理状态
        FluidCloudNotificationManager manager =
                FluidCloudNotificationManager.getInstance(context);
        if (activityId != null) {
            manager.endNotification(activityId);
        }
    }
}
