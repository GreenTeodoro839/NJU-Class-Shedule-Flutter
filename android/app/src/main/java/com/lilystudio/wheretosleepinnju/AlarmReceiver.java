package com.lilystudio.wheretosleepinnju;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * AlarmManager 触发的广播接收器
 * <p>
 * 即使 App 进程不存在，系统也会唤醒此 Receiver。
 * 收到闹钟后启动 ClassReminderService 发出流体云通知。
 */
public class AlarmReceiver extends BroadcastReceiver {

    private static final String TAG = "AlarmReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        String activityId = intent.getStringExtra("activity_id");
        String courseName = intent.getStringExtra("course_name");
        String classroom  = intent.getStringExtra("classroom");
        String teacher    = intent.getStringExtra("teacher");
        long startTimeMs  = intent.getLongExtra("start_time_ms", 0);
        long endTimeMs    = intent.getLongExtra("end_time_ms", 0);
        int color         = intent.getIntExtra("color", 0);

        Log.i(TAG, "闹钟触发: " + courseName + " (activityId=" + activityId + ")");

        // 检查功能是否仍启用
        ClassAlarmScheduler scheduler = new ClassAlarmScheduler(context);
        if (!scheduler.isEnabled()) {
            Log.i(TAG, "功能已关闭，忽略闹钟");
            return;
        }

        // 课程已结束则忽略
        if (endTimeMs > 0 && System.currentTimeMillis() >= endTimeMs) {
            Log.i(TAG, "课程已结束，忽略闹钟");
            return;
        }

        if (activityId == null || courseName == null || startTimeMs == 0) {
            Log.w(TAG, "闹钟参数不完整，忽略");
            return;
        }

        // 启动前台服务发出通知
        ClassReminderService.startReminder(
                context, activityId, courseName, classroom, teacher,
                startTimeMs, endTimeMs, color);
    }
}
