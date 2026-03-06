package com.lilystudio.wheretosleepinnju;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 流体云通知管理器
 * <p>
 * 使用 Android 原生 Live Update Notification API:
 * - setOngoing(true) + FLAG_ONGOING_EVENT
 * - EXTRA_REQUEST_PROMOTED_ONGOING (Android 16+)
 * - setUsesChronometer / setChronometerCountDown 实现倒计时
 * - setShortCriticalText 显示状态芯片文字
 * <p>
 * ColorOS 16 会自动将符合条件的 Live Update 通知映射为流体云胶囊/卡片,
 * 在状态栏、锁屏、通知中心等处展示。
 * <p>
 * 对于非 ColorOS 系统，通知同样以 Android 原生 ongoing notification 形式展示,
 * 保证功能降级兼容。
 */
public class FluidCloudNotificationManager {

    private static final String TAG = "FluidCloudNotif";

    // 通知渠道
    public static final String CHANNEL_ID_CLASS_REMINDER = "class_reminder_live";
    public static final String CHANNEL_ID_CLASS_ONGOING  = "class_ongoing_live";

    // 通知 ID 基础值
    private static final int NOTIFICATION_ID_BASE = 20000;

    // 单例
    private static FluidCloudNotificationManager sInstance;

    private final Context mContext;
    private final NotificationManager mNotifManager;
    private final Handler mHandler;

    // 当前活跃的通知映射: activityId -> notificationId
    private final ConcurrentHashMap<String, Integer> mActiveNotifications = new ConcurrentHashMap<>();
    private int mNextNotifId = NOTIFICATION_ID_BASE;

    // -----------------------------------------------------------
    // 初始化
    // -----------------------------------------------------------

    public static synchronized FluidCloudNotificationManager getInstance(Context context) {
        if (sInstance == null) {
            sInstance = new FluidCloudNotificationManager(context.getApplicationContext());
        }
        return sInstance;
    }

    private FluidCloudNotificationManager(Context context) {
        mContext = context;
        mNotifManager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        mHandler = new Handler(Looper.getMainLooper());
        createNotificationChannels();
    }

    /**
     * 创建通知渠道 (Android 8.0+)
     */
    private void createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;

        // 课前提醒渠道 - 重要度 DEFAULT，不过度打扰但可见
        NotificationChannel reminderChannel = new NotificationChannel(
                CHANNEL_ID_CLASS_REMINDER,
                "课前提醒",
                NotificationManager.IMPORTANCE_DEFAULT
        );
        reminderChannel.setDescription("上课前的流体云倒计时提醒");
        reminderChannel.setShowBadge(false);
        // 流体云映射要求: 不要设置太低的重要度
        reminderChannel.enableVibration(false);
        reminderChannel.setSound(null, null);

        // 上课中渠道 - 重要度 LOW，静默显示
        NotificationChannel ongoingChannel = new NotificationChannel(
                CHANNEL_ID_CLASS_ONGOING,
                "上课中",
                NotificationManager.IMPORTANCE_LOW
        );
        ongoingChannel.setDescription("正在上课的状态显示");
        ongoingChannel.setShowBadge(false);

        mNotifManager.createNotificationChannel(reminderChannel);
        mNotifManager.createNotificationChannel(ongoingChannel);

        Log.i(TAG, "通知渠道创建完成");
    }

    // -----------------------------------------------------------
    // 核心 API：启动课前倒计时通知（流体云胶囊）
    // -----------------------------------------------------------

    /**
     * 启动课前提醒通知
     * <p>
     * 通知特征:
     * - ongoing + promoted → 触发流体云胶囊
     * - chronometerCountDown → 状态栏显示倒计时
     * - BigTextStyle → 展开卡片显示详情
     *
     * @param activityId  活动唯一ID
     * @param courseName  课程名称
     * @param classroom   教室 (可空)
     * @param teacher     教师 (可空)
     * @param startTimeMs 上课开始时间的 Unix 毫秒时间戳
     * @param endTimeMs   下课结束时间的 Unix 毫秒时间戳
     * @param color       课程主题色 (ARGB int, 0 则使用默认)
     */
    public void startClassReminder(String activityId,
                                   String courseName,
                                   String classroom,
                                   String teacher,
                                   long startTimeMs,
                                   long endTimeMs,
                                   int color) {
        Log.i(TAG, "startClassReminder: " + courseName + " @ " + classroom);

        int notifId = allocateNotifId(activityId);
        long now = System.currentTimeMillis();
        long minutesLeft = Math.max(0, (startTimeMs - now) / 60000);

        // 构造点击意图 → 打开 App
        Intent launchIntent = mContext.getPackageManager()
                .getLaunchIntentForPackage(mContext.getPackageName());
        if (launchIntent == null) {
            launchIntent = new Intent(mContext, MainActivity.class);
        }
        launchIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(
                mContext, notifId, launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // 构造 dismiss 意图
        Intent dismissIntent = new Intent(mContext, NotificationDismissReceiver.class);
        dismissIntent.putExtra("activity_id", activityId);
        PendingIntent deleteIntent = PendingIntent.getBroadcast(
                mContext, notifId + 50000, dismissIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // 详情文本
        String detailText = buildDetailText(classroom, teacher, startTimeMs, endTimeMs);
        String shortText = minutesLeft + "min";

        // ---- 构建通知 ----
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(mContext, CHANNEL_ID_CLASS_REMINDER);
        } else {
            builder = new Notification.Builder(mContext);
        }

        builder.setContentTitle("📚 " + courseName)
                .setContentText(classroom != null ? classroom + " · 还有" + minutesLeft + "分钟" : "还有" + minutesLeft + "分钟上课")
                .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
                .setContentIntent(contentIntent)
                .setDeleteIntent(deleteIntent)
                .setOngoing(true)                       // FLAG_ONGOING_EVENT → 流体云前提
                .setOnlyAlertOnce(true)                 // 更新时不重复响铃
                .setAutoCancel(false)
                .setCategory(Notification.CATEGORY_EVENT)
                .setVisibility(Notification.VISIBILITY_PUBLIC);

        // Android 16+ 的 Live Update 特性
        if (Build.VERSION.SDK_INT >= 36) {
            try {
                // 请求 promoted ongoing → 流体云胶囊
                builder.getExtras().putBoolean("android.requestPromotedOngoing", true);
            } catch (Exception e) {
                Log.w(TAG, "设置 promoted ongoing 失败 (可能API未生效): " + e.getMessage());
            }
        }

        // 倒计时计时器 → 状态栏芯片显示 "Xmin"
        builder.setWhen(startTimeMs)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true);

        // BigTextStyle → 展开时显示详细信息
        Notification.BigTextStyle bigTextStyle = new Notification.BigTextStyle()
                .bigText(detailText)
                .setBigContentTitle("📚 " + courseName)
                .setSummaryText("课前提醒");
        builder.setStyle(bigTextStyle);

        // 设置课程主题色
        if (color != 0) {
            builder.setColor(color);
        }

        // 发出通知
        Notification notification = builder.build();
        mNotifManager.notify(notifId, notification);

        Log.i(TAG, "课前提醒通知已发出: id=" + notifId + ", " + courseName);
    }

    // -----------------------------------------------------------
    // 核心 API：更新通知状态（实时刷新倒计时/状态）
    // -----------------------------------------------------------

    /**
     * 更新已有通知的状态
     * 主要用于: 倒计时数值更新、切换到"上课中"状态等
     */
    public void updateNotification(String activityId,
                                   String courseName,
                                   String classroom,
                                   String statusText,
                                   long whenMs,
                                   boolean isOngoing,
                                   boolean isCountDown) {
        Integer notifId = mActiveNotifications.get(activityId);
        if (notifId == null) {
            Log.w(TAG, "updateNotification: 找不到活跃通知 " + activityId);
            return;
        }

        Intent launchIntent = mContext.getPackageManager()
                .getLaunchIntentForPackage(mContext.getPackageName());
        if (launchIntent == null) {
            launchIntent = new Intent(mContext, MainActivity.class);
        }
        launchIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(
                mContext, notifId, launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String channelId = isOngoing ? CHANNEL_ID_CLASS_ONGOING : CHANNEL_ID_CLASS_REMINDER;

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(mContext, channelId);
        } else {
            builder = new Notification.Builder(mContext);
        }

        builder.setContentTitle(courseName)
                .setContentText(statusText)
                .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
                .setContentIntent(contentIntent)
                .setOngoing(isOngoing)
                .setOnlyAlertOnce(true)
                .setAutoCancel(!isOngoing)
                .setCategory(Notification.CATEGORY_EVENT)
                .setVisibility(Notification.VISIBILITY_PUBLIC);

        if (isOngoing && Build.VERSION.SDK_INT >= 36) {
            try {
                builder.getExtras().putBoolean("android.requestPromotedOngoing", true);
            } catch (Exception e) {
                // ignore
            }
        }

        if (whenMs > 0) {
            builder.setWhen(whenMs)
                    .setShowWhen(true)
                    .setUsesChronometer(true)
                    .setChronometerCountDown(isCountDown);
        }

        mNotifManager.notify(notifId, builder.build());
    }

    // -----------------------------------------------------------
    // 核心 API：结束通知
    // -----------------------------------------------------------

    /**
     * 结束并移除通知
     */
    public void endNotification(String activityId) {
        Integer notifId = mActiveNotifications.remove(activityId);
        if (notifId != null) {
            mNotifManager.cancel(notifId);
            Log.i(TAG, "通知已结束: " + activityId);
        }
    }

    /**
     * 结束所有活跃通知
     */
    public void endAllNotifications() {
        for (Map.Entry<String, Integer> entry : mActiveNotifications.entrySet()) {
            mNotifManager.cancel(entry.getValue());
        }
        mActiveNotifications.clear();
        Log.i(TAG, "所有通知已清除");
    }

    // -----------------------------------------------------------
    // 辅助方法
    // -----------------------------------------------------------

    private int allocateNotifId(String activityId) {
        Integer existing = mActiveNotifications.get(activityId);
        if (existing != null) return existing;
        int id = mNextNotifId++;
        mActiveNotifications.put(activityId, id);
        return id;
    }

    private String buildDetailText(String classroom, String teacher,
                                   long startTimeMs, long endTimeMs) {
        SimpleDateFormat sdf = new SimpleDateFormat("HH:mm", Locale.getDefault());
        StringBuilder sb = new StringBuilder();

        if (classroom != null && !classroom.isEmpty()) {
            sb.append("📍 ").append(classroom).append("\n");
        }
        if (teacher != null && !teacher.isEmpty()) {
            sb.append("👤 ").append(teacher).append("\n");
        }
        sb.append("⏰ ")
                .append(sdf.format(new Date(startTimeMs)))
                .append(" - ")
                .append(sdf.format(new Date(endTimeMs)));

        return sb.toString();
    }

    /**
     * 检查是否是 ColorOS/OPPO 系统
     */
    public static boolean isColorOS() {
        try {
            String brand = Build.BRAND.toLowerCase(Locale.ROOT);
            String manufacturer = Build.MANUFACTURER.toLowerCase(Locale.ROOT);
            return brand.contains("oppo") || brand.contains("oneplus") || brand.contains("realme")
                    || manufacturer.contains("oppo") || manufacturer.contains("oneplus") || manufacturer.contains("realme");
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 检查 Android 版本是否支持 Live Update
     */
    public static boolean supportsLiveUpdate() {
        return Build.VERSION.SDK_INT >= 36; // Android 16+
    }

    /**
     * 获取当前活跃通知数量
     */
    public int getActiveCount() {
        return mActiveNotifications.size();
    }
}
