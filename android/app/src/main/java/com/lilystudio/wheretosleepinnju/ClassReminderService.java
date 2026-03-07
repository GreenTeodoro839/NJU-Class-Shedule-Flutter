package com.lilystudio.wheretosleepinnju;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * 课前提醒前台服务
 * <p>
 * 职责:
 * 1. 维护一个活跃的课程提醒列表
 * 2. 每 30 秒更新一次通知状态（倒计时递减、状态切换）
 * 3. 在课程开始后切换为"上课中"状态
 * 4. 课程结束后自动结束通知并停止自身
 */
public class ClassReminderService extends Service {

    private static final String TAG = "ClassReminderSvc";
    private static final String CHANNEL_ID_SERVICE = "class_reminder_service";
    private static final int SERVICE_NOTIF_ID = 19999;
    private static final long UPDATE_INTERVAL_MS = 30_000; // 30秒更新一次

    // Actions
    public static final String ACTION_START_REMINDER = "com.wheretosleepinnju.START_REMINDER";
    public static final String ACTION_STOP_REMINDER  = "com.wheretosleepinnju.STOP_REMINDER";
    public static final String ACTION_STOP_ALL       = "com.wheretosleepinnju.STOP_ALL";

    private Handler mHandler;
    private final List<ReminderTask> mTasks = new ArrayList<>();
    private boolean mRunning = false;

    // 内部数据结构
    static class ReminderTask {
        String activityId;
        String courseName;
        String classroom;
        String teacher;
        long startTimeMs;
        long endTimeMs;
        int color;
        boolean notifiedStart = false;   // 是否已发出上课通知
    }

    @Override
    public void onCreate() {
        super.onCreate();
        mHandler = new Handler(Looper.getMainLooper());
        createServiceChannel();
        Log.i(TAG, "Service created");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_NOT_STICKY;

        String action = intent.getAction();
        if (action == null) action = ACTION_START_REMINDER;

        switch (action) {
            case ACTION_START_REMINDER:
                handleStartReminder(intent);
                break;
            case ACTION_STOP_REMINDER:
                handleStopReminder(intent);
                break;
            case ACTION_STOP_ALL:
                handleStopAll();
                break;
        }

        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        mRunning = false;
        mHandler.removeCallbacksAndMessages(null);
        Log.i(TAG, "Service destroyed");
        super.onDestroy();
    }

    // -----------------------------------------------------------
    // 处理 Start
    // -----------------------------------------------------------

    private void handleStartReminder(Intent intent) {
        ReminderTask task = new ReminderTask();
        task.activityId = intent.getStringExtra("activity_id");
        task.courseName = intent.getStringExtra("course_name");
        task.classroom  = intent.getStringExtra("classroom");
        task.teacher    = intent.getStringExtra("teacher");
        task.startTimeMs = intent.getLongExtra("start_time_ms", 0);
        task.endTimeMs   = intent.getLongExtra("end_time_ms", 0);
        task.color       = intent.getIntExtra("color", 0);

        if (task.activityId == null || task.startTimeMs == 0) {
            Log.w(TAG, "无效的提醒参数，忽略");
            return;
        }

        // 去重
        Iterator<ReminderTask> it = mTasks.iterator();
        while (it.hasNext()) {
            if (it.next().activityId.equals(task.activityId)) {
                it.remove();
            }
        }
        mTasks.add(task);

        // 立即发出通知
        FluidCloudNotificationManager manager =
                FluidCloudNotificationManager.getInstance(this);
        manager.startClassReminder(
                task.activityId,
                task.courseName,
                task.classroom,
                task.teacher,
                task.startTimeMs,
                task.endTimeMs,
                task.color
        );

        // 确保前台服务运行
        ensureForeground();
        ensureUpdateLoop();

        Log.i(TAG, "开始提醒: " + task.courseName + " (共 " + mTasks.size() + " 个任务)");
    }

    private void handleStopReminder(Intent intent) {
        String activityId = intent.getStringExtra("activity_id");
        if (activityId == null) return;

        FluidCloudNotificationManager.getInstance(this).endNotification(activityId);
        mTasks.removeIf(t -> t.activityId.equals(activityId));

        if (mTasks.isEmpty()) {
            stopSelfSafely();
        }
    }

    private void handleStopAll() {
        FluidCloudNotificationManager.getInstance(this).endAllNotifications();
        mTasks.clear();
        stopSelfSafely();
    }

    // -----------------------------------------------------------
    // 周期更新逻辑
    // -----------------------------------------------------------

    private final Runnable mUpdateRunnable = new Runnable() {
        @Override
        public void run() {
            if (!mRunning) return;
            performUpdate();
            mHandler.postDelayed(this, UPDATE_INTERVAL_MS);
        }
    };

    private void ensureUpdateLoop() {
        if (!mRunning) {
            mRunning = true;
            mHandler.postDelayed(mUpdateRunnable, UPDATE_INTERVAL_MS);
        }
    }

    private void performUpdate() {
        long now = System.currentTimeMillis();
        FluidCloudNotificationManager manager =
                FluidCloudNotificationManager.getInstance(this);

        Iterator<ReminderTask> it = mTasks.iterator();
        while (it.hasNext()) {
            ReminderTask task = it.next();

            // 课程已结束 → 移除
            if (now >= task.endTimeMs) {
                manager.endNotification(task.activityId);
                it.remove();
                Log.i(TAG, "课程结束，移除通知: " + task.courseName);
                continue;
            }

            // 课程已开始 → 切换为"上课中"
            if (now >= task.startTimeMs && !task.notifiedStart) {
                task.notifiedStart = true;
                manager.updateNotification(
                        task.activityId,
                        "🎓 " + task.courseName,
                        task.classroom,
                        (task.classroom != null ? task.classroom + " · " : "") + "正在上课",
                        task.endTimeMs,            // 倒计时到下课
                        true,                      // ongoing
                        true                       // countdown to end
                );
                Log.i(TAG, "切换为上课中: " + task.courseName);
                continue;
            }

            // 课前倒计时中 → 更新剩余时间文本
            if (now < task.startTimeMs) {
                long minLeft = (task.startTimeMs - now) / 60000;
                String statusText;
                if (minLeft <= 1) {
                    statusText = (task.classroom != null ? task.classroom + " · " : "") + "即将开始";
                } else {
                    statusText = (task.classroom != null ? task.classroom + " · " : "") + "还有" + minLeft + "分钟";
                }
                // Chronometer 自动倒计时，这里只需更新文本
                manager.updateNotification(
                        task.activityId,
                        "📚 " + task.courseName,
                        task.classroom,
                        statusText,
                        task.startTimeMs,
                        true,
                        true
                );
            }
        }

        // 所有任务完成 → 停止服务
        if (mTasks.isEmpty()) {
            stopSelfSafely();
        }
    }

    // -----------------------------------------------------------
    // 前台服务
    // -----------------------------------------------------------

    private void createServiceChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID_SERVICE,
                "课表提醒服务",
                NotificationManager.IMPORTANCE_MIN  // 最低重要度，仅服务保活
        );
        channel.setDescription("保持课前提醒倒计时运行");
        channel.setShowBadge(false);
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.createNotificationChannel(channel);
    }

    private void ensureForeground() {
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(this, CHANNEL_ID_SERVICE);
        } else {
            builder = new Notification.Builder(this);
        }

        Notification notification = builder
                .setContentTitle("南哪课表")
                .setContentText("课前提醒运行中")
                .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
                .setOngoing(true)
                .build();

        try {
            if (Build.VERSION.SDK_INT >= 34) {
                // Android 14+ 必须传 foregroundServiceType，否则崩溃
                startForeground(SERVICE_NOTIF_ID, notification,
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(SERVICE_NOTIF_ID, notification);
            }
            Log.i(TAG, "前台服务启动成功");
        } catch (Exception e) {
            Log.e(TAG, "startForeground 失败: " + e.getMessage(), e);
        }
    }

    private void stopSelfSafely() {
        mRunning = false;
        mHandler.removeCallbacksAndMessages(null);
        try {
            stopForeground(true);
        } catch (Exception e) {
            // ignore
        }
        stopSelf();
        Log.i(TAG, "服务已停止");
    }

    // -----------------------------------------------------------
    // 静态便捷方法
    // -----------------------------------------------------------

    /**
     * 快捷启动一个课前提醒
     */
    public static void startReminder(Context context, String activityId,
                                     String courseName, String classroom, String teacher,
                                     long startTimeMs, long endTimeMs, int color) {
        Intent intent = new Intent(context, ClassReminderService.class);
        intent.setAction(ACTION_START_REMINDER);
        intent.putExtra("activity_id", activityId);
        intent.putExtra("course_name", courseName);
        intent.putExtra("classroom", classroom);
        intent.putExtra("teacher", teacher);
        intent.putExtra("start_time_ms", startTimeMs);
        intent.putExtra("end_time_ms", endTimeMs);
        intent.putExtra("color", color);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    /**
     * 停止指定提醒
     */
    public static void stopReminder(Context context, String activityId) {
        Intent intent = new Intent(context, ClassReminderService.class);
        intent.setAction(ACTION_STOP_REMINDER);
        intent.putExtra("activity_id", activityId);
        context.startService(intent);
    }

    /**
     * 停止所有提醒
     */
    public static void stopAllReminders(Context context) {
        Intent intent = new Intent(context, ClassReminderService.class);
        intent.setAction(ACTION_STOP_ALL);
        context.startService(intent);
    }
}
