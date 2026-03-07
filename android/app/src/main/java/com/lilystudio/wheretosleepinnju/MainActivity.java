package com.lilystudio.wheretosleepinnju;

import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import io.flutter.embedding.android.FlutterActivity;
import io.flutter.embedding.engine.FlutterEngine;
import io.flutter.plugin.common.MethodCall;
import io.flutter.plugin.common.MethodChannel;

public class MainActivity extends FlutterActivity {

    private static final String TAG = "MainActivity";
    private static final String CHANNEL_FLUID_CLOUD = "com.wheretosleepinnju/fluid_cloud";

    @Override
    public void configureFlutterEngine(FlutterEngine flutterEngine) {
        super.configureFlutterEngine(flutterEngine);

        // 注册流体云通知 MethodChannel
        new MethodChannel(flutterEngine.getDartExecutor().getBinaryMessenger(), CHANNEL_FLUID_CLOUD)
                .setMethodCallHandler(this::handleFluidCloudCall);

        Log.i(TAG, "MethodChannel 已注册: " + CHANNEL_FLUID_CLOUD);
    }

    /**
     * 处理来自 Flutter 的流体云通知调用
     */
    private void handleFluidCloudCall(MethodCall call, MethodChannel.Result result) {
        Log.i(TAG, "收到 Flutter 调用: " + call.method);

        try {
            switch (call.method) {
                case "startClassReminder":
                    handleStartClassReminder(call, result);
                    break;

                case "updateNotification":
                    handleUpdateNotification(call, result);
                    break;

                case "endNotification":
                    handleEndNotification(call, result);
                    break;

                case "endAllNotifications":
                    FluidCloudNotificationManager.getInstance(this).endAllNotifications();
                    ClassReminderService.stopAllReminders(this);
                    result.success(true);
                    break;

                case "isFluidCloudSupported": {
                    Map<String, Object> info = new HashMap<>();
                    info.put("isColorOS", FluidCloudNotificationManager.isColorOS());
                    info.put("supportsLiveUpdate", FluidCloudNotificationManager.supportsLiveUpdate());
                    info.put("sdkVersion", Build.VERSION.SDK_INT);
                    info.put("brand", Build.BRAND);
                    result.success(info);
                    break;
                }

                case "getActiveCount":
                    int count = FluidCloudNotificationManager.getInstance(this).getActiveCount();
                    result.success(count);
                    break;

                // ---- AlarmManager 离线调度 ----

                case "setFluidCloudEnabled": {
                    Boolean enabled = call.argument("enabled");
                    ClassAlarmScheduler alarmScheduler = new ClassAlarmScheduler(this);
                    alarmScheduler.setEnabled(enabled != null && enabled);
                    // setEnabled(false) 内部会自动 cancelAll()
                    result.success(true);
                    break;
                }

                case "getFluidCloudEnabled": {
                    ClassAlarmScheduler alarmScheduler = new ClassAlarmScheduler(this);
                    result.success(alarmScheduler.isEnabled());
                    break;
                }

                case "scheduleAlarms": {
                    String alarmsJson = call.argument("alarmsJson");
                    if (alarmsJson == null) {
                        result.error("INVALID_ARGS", "缺少 alarmsJson", null);
                        break;
                    }
                    ClassAlarmScheduler alarmScheduler = new ClassAlarmScheduler(this);
                    alarmScheduler.scheduleBatch(alarmsJson);
                    result.success(true);
                    break;
                }

                case "cancelAllAlarms": {
                    ClassAlarmScheduler alarmScheduler = new ClassAlarmScheduler(this);
                    alarmScheduler.cancelAll();
                    result.success(true);
                    break;
                }

                case "testNotification": {
                    // 立即发一个测试通知，验证通知通道是否正常
                    Log.i(TAG, "发送测试通知...");
                    try {
                        long now = System.currentTimeMillis();
                        FluidCloudNotificationManager.getInstance(this).startClassReminder(
                                "test_" + now,
                                "测试课程",
                                "测试教室 A101",
                                "测试教师",
                                now + 60000,   // 1分钟后"上课"
                                now + 3600000, // 1小时后"下课"
                                0
                        );
                        result.success(true);
                        Log.i(TAG, "✅ 测试通知已发出");
                    } catch (Exception e) {
                        Log.e(TAG, "❌ 测试通知失败: " + e.getMessage(), e);
                        result.error("TEST_FAILED", e.getMessage(), null);
                    }
                    break;
                }

                default:
                    result.notImplemented();
            }
        } catch (Exception e) {
            Log.e(TAG, "处理调用失败: " + e.getMessage(), e);
            result.error("FLUID_CLOUD_ERROR", e.getMessage(), null);
        }
    }

    private void handleStartClassReminder(MethodCall call, MethodChannel.Result result) {
        String activityId = call.argument("activityId");
        String courseName = call.argument("courseName");
        String classroom  = call.argument("classroom");
        String teacher    = call.argument("teacher");

        // 时间参数
        long startTimeMs = parseLongArg(call.argument("startTimeMs"));
        long endTimeMs   = parseLongArg(call.argument("endTimeMs"));

        Log.i(TAG, "startClassReminder: " + courseName
                + " start=" + startTimeMs + " end=" + endTimeMs
                + " classroom=" + classroom);

        // 颜色
        int color = 0;
        String colorStr = call.argument("color");
        if (colorStr != null && !colorStr.isEmpty()) {
            try {
                color = Color.parseColor(colorStr);
            } catch (Exception e) {
                Log.w(TAG, "颜色解析失败: " + colorStr);
            }
        }

        if (activityId == null || courseName == null || startTimeMs == 0) {
            Log.e(TAG, "参数无效: activityId=" + activityId
                    + " courseName=" + courseName + " startTimeMs=" + startTimeMs);
            result.error("INVALID_ARGS", "缺少必要参数: activityId, courseName, startTimeMs", null);
            return;
        }

        // 先直接发出通知（不依赖 Service，确保通知一定出现）
        try {
            FluidCloudNotificationManager.getInstance(this).startClassReminder(
                    activityId, courseName, classroom, teacher,
                    startTimeMs, endTimeMs, color);
            Log.i(TAG, "✅ 通知已直接发出: " + courseName);
        } catch (Exception e) {
            Log.e(TAG, "❌ 直接发通知失败: " + e.getMessage(), e);
        }

        // 再启动前台服务维持倒计时更新（如果失败，至少通知已经在了）
        try {
            ClassReminderService.startReminder(
                    this, activityId, courseName, classroom, teacher,
                    startTimeMs, endTimeMs, color);
            Log.i(TAG, "前台服务已启动");
        } catch (Exception e) {
            Log.w(TAG, "前台服务启动失败（通知仍然有效）: " + e.getMessage());
        }

        result.success(true);
    }

    private void handleUpdateNotification(MethodCall call, MethodChannel.Result result) {
        String activityId = call.argument("activityId");
        String courseName = call.argument("courseName");
        String classroom  = call.argument("classroom");
        String statusText = call.argument("statusText");
        long whenMs = parseLongArg(call.argument("whenMs"));

        Boolean isOngoing   = call.argument("isOngoing");
        Boolean isCountDown = call.argument("isCountDown");

        FluidCloudNotificationManager.getInstance(this).updateNotification(
                activityId, courseName, classroom, statusText,
                whenMs,
                isOngoing != null ? isOngoing : true,
                isCountDown != null ? isCountDown : true
        );

        result.success(true);
    }

    private void handleEndNotification(MethodCall call, MethodChannel.Result result) {
        String activityId = call.argument("activityId");
        if (activityId != null) {
            FluidCloudNotificationManager.getInstance(this).endNotification(activityId);
            ClassReminderService.stopReminder(this, activityId);
        }
        result.success(true);
    }

    /**
     * 从 MethodCall 参数安全地解析 long 值
     * 支持 Long / Integer / String("HH:mm" 或 ISO8601) 类型
     */
    private long parseLongArg(Object obj) {
        if (obj == null) return 0;
        if (obj instanceof Long) return (Long) obj;
        if (obj instanceof Integer) return ((Integer) obj).longValue();
        if (obj instanceof Double) return ((Double) obj).longValue();
        if (obj instanceof String) return parseTimeToMs((String) obj);
        return 0;
    }

    /**
     * 解析 "HH:mm" 格式的时间字符串为今天的 Unix 毫秒时间戳
     */
    private long parseTimeToMs(String timeStr) {
        try {
            if (timeStr.contains("T") || timeStr.length() > 10) {
                // ISO8601 格式
                SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.getDefault());
                return sdf.parse(timeStr).getTime();
            }
            // "HH:mm" 格式 → 今天
            String[] parts = timeStr.split(":");
            Calendar cal = Calendar.getInstance();
            cal.set(Calendar.HOUR_OF_DAY, Integer.parseInt(parts[0]));
            cal.set(Calendar.MINUTE, Integer.parseInt(parts[1]));
            cal.set(Calendar.SECOND, 0);
            cal.set(Calendar.MILLISECOND, 0);
            return cal.getTimeInMillis();
        } catch (Exception e) {
            Log.w(TAG, "时间解析失败: " + timeStr + " → " + e.getMessage());
            return 0;
        }
    }
}
