package com.lilystudio.wheretosleepinnju;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * 课程闹钟调度器
 * <p>
 * 使用 AlarmManager 设置精确闹钟，确保 App 被杀后仍能准时触发课前提醒。
 * 所有已调度的闹钟元数据持久化在 SharedPreferences 中，
 * 设备重启后由 BootReceiver 重新注册。
 * <p>
 * 功能开关关闭时，调用 {@link #cancelAll()} 清除全部闹钟 + 持久化数据。
 */
public class ClassAlarmScheduler {

    private static final String TAG = "ClassAlarmScheduler";
    private static final String PREFS_NAME = "fluid_cloud_alarms";
    private static final String KEY_ALARMS = "scheduled_alarms";
    private static final String KEY_ENABLED = "fluid_cloud_enabled";

    private final Context mContext;
    private final AlarmManager mAlarmManager;
    private final SharedPreferences mPrefs;

    public ClassAlarmScheduler(Context context) {
        mContext = context.getApplicationContext();
        mAlarmManager = (AlarmManager) mContext.getSystemService(Context.ALARM_SERVICE);
        mPrefs = mContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    // -----------------------------------------------------------
    // 功能开关
    // -----------------------------------------------------------

    /** 全局开关是否启用 */
    public boolean isEnabled() {
        return mPrefs.getBoolean(KEY_ENABLED, false);
    }

    /** 设置全局开关，关闭时自动清除所有闹钟 */
    public void setEnabled(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_ENABLED, enabled).apply();
        if (!enabled) {
            cancelAll();
        }
    }

    // -----------------------------------------------------------
    // 调度单个闹钟
    // -----------------------------------------------------------

    /**
     * 为一门课调度闹钟
     *
     * @param activityId  唯一标识
     * @param courseName  课程名
     * @param classroom   教室
     * @param teacher     教师
     * @param triggerAtMs 闹钟触发时间 (课前 N 分钟的 Unix ms)
     * @param startTimeMs 上课时间
     * @param endTimeMs   下课时间
     * @param color       颜色
     */
    public void scheduleAlarm(String activityId, String courseName,
                              String classroom, String teacher,
                              long triggerAtMs, long startTimeMs,
                              long endTimeMs, int color) {
        if (!isEnabled()) {
            Log.w(TAG, "功能未启用，跳过调度: " + activityId);
            return;
        }

        // 已过时间不调度
        if (triggerAtMs <= System.currentTimeMillis()) {
            Log.w(TAG, "触发时间已过，跳过: " + activityId);
            return;
        }

        // 构建 Intent → AlarmReceiver
        Intent intent = new Intent(mContext, AlarmReceiver.class);
        intent.setAction("com.wheretosleepinnju.ALARM_" + activityId);
        intent.putExtra("activity_id", activityId);
        intent.putExtra("course_name", courseName);
        intent.putExtra("classroom", classroom);
        intent.putExtra("teacher", teacher);
        intent.putExtra("start_time_ms", startTimeMs);
        intent.putExtra("end_time_ms", endTimeMs);
        intent.putExtra("color", color);

        int requestCode = activityId.hashCode() & 0x7FFFFFFF;
        PendingIntent pi = PendingIntent.getBroadcast(
                mContext, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // 设置精确闹钟
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Android 12+ 需要检查精确闹钟权限
                if (mAlarmManager.canScheduleExactAlarms()) {
                    mAlarmManager.setExactAndAllowWhileIdle(
                            AlarmManager.RTC_WAKEUP, triggerAtMs, pi);
                } else {
                    // 降级为非精确闹钟
                    mAlarmManager.setAndAllowWhileIdle(
                            AlarmManager.RTC_WAKEUP, triggerAtMs, pi);
                    Log.w(TAG, "无精确闹钟权限，使用非精确闹钟: " + activityId);
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                mAlarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP, triggerAtMs, pi);
            } else {
                mAlarmManager.setExact(
                        AlarmManager.RTC_WAKEUP, triggerAtMs, pi);
            }
            Log.i(TAG, "闹钟已调度: " + courseName + " @ " +
                    new java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                            .format(new java.util.Date(triggerAtMs)));
        } catch (SecurityException e) {
            // 没有 SCHEDULE_EXACT_ALARM 权限，降级
            mAlarmManager.set(AlarmManager.RTC_WAKEUP, triggerAtMs, pi);
            Log.w(TAG, "精确闹钟权限不足，降级: " + e.getMessage());
        }

        // 持久化
        persistAlarm(activityId, courseName, classroom, teacher,
                triggerAtMs, startTimeMs, endTimeMs, color);
    }

    // -----------------------------------------------------------
    // 批量调度（从 Flutter 传入）
    // -----------------------------------------------------------

    /**
     * 批量调度：先清除旧闹钟，再设置新的
     * @param alarmsJson JSON 数组字符串
     */
    public void scheduleBatch(String alarmsJson) {
        cancelAll();
        if (!isEnabled()) return;

        try {
            JSONArray arr = new JSONArray(alarmsJson);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.getJSONObject(i);
                scheduleAlarm(
                        obj.getString("activityId"),
                        obj.getString("courseName"),
                        obj.optString("classroom", null),
                        obj.optString("teacher", null),
                        obj.getLong("triggerAtMs"),
                        obj.getLong("startTimeMs"),
                        obj.getLong("endTimeMs"),
                        obj.optInt("color", 0)
                );
            }
            Log.i(TAG, "批量调度完成: " + arr.length() + " 个闹钟");
        } catch (Exception e) {
            Log.e(TAG, "批量调度解析失败: " + e.getMessage());
        }
    }

    // -----------------------------------------------------------
    // 取消
    // -----------------------------------------------------------

    /** 取消单个闹钟 */
    public void cancelAlarm(String activityId) {
        Intent intent = new Intent(mContext, AlarmReceiver.class);
        intent.setAction("com.wheretosleepinnju.ALARM_" + activityId);

        int requestCode = activityId.hashCode() & 0x7FFFFFFF;
        PendingIntent pi = PendingIntent.getBroadcast(
                mContext, requestCode, intent,
                PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
        if (pi != null) {
            mAlarmManager.cancel(pi);
            pi.cancel();
        }

        removePersistedAlarm(activityId);
        Log.i(TAG, "闹钟已取消: " + activityId);
    }

    /** 取消所有闹钟并清除持久化数据 */
    public void cancelAll() {
        List<JSONObject> alarms = loadPersistedAlarms();
        for (JSONObject alarm : alarms) {
            try {
                String activityId = alarm.getString("activityId");
                Intent intent = new Intent(mContext, AlarmReceiver.class);
                intent.setAction("com.wheretosleepinnju.ALARM_" + activityId);

                int requestCode = activityId.hashCode() & 0x7FFFFFFF;
                PendingIntent pi = PendingIntent.getBroadcast(
                        mContext, requestCode, intent,
                        PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
                if (pi != null) {
                    mAlarmManager.cancel(pi);
                    pi.cancel();
                }
            } catch (Exception e) {
                // 忽略单个取消失败
            }
        }

        // 清空持久化
        mPrefs.edit().remove(KEY_ALARMS).apply();

        // 同时停止前台服务和通知
        ClassReminderService.stopAllReminders(mContext);
        FluidCloudNotificationManager.getInstance(mContext).endAllNotifications();

        Log.i(TAG, "所有闹钟已取消，持久化数据已清除");
    }

    // -----------------------------------------------------------
    // 重启后恢复闹钟
    // -----------------------------------------------------------

    /** 设备重启后重新注册所有未过期的闹钟 */
    public void rescheduleAfterBoot() {
        if (!isEnabled()) {
            Log.i(TAG, "功能未启用，跳过重启恢复");
            return;
        }

        List<JSONObject> alarms = loadPersistedAlarms();
        long now = System.currentTimeMillis();
        int rescheduled = 0;
        int expired = 0;

        for (JSONObject alarm : alarms) {
            try {
                long triggerAtMs = alarm.getLong("triggerAtMs");
                long endTimeMs = alarm.getLong("endTimeMs");

                // 课程已结束，跳过
                if (now >= endTimeMs) {
                    expired++;
                    continue;
                }

                // 触发时间已过但课还没结束 → 立即触发
                long effectiveTrigger = Math.max(triggerAtMs, now + 1000);

                scheduleAlarm(
                        alarm.getString("activityId"),
                        alarm.getString("courseName"),
                        alarm.optString("classroom", null),
                        alarm.optString("teacher", null),
                        effectiveTrigger,
                        alarm.getLong("startTimeMs"),
                        alarm.getLong("endTimeMs"),
                        alarm.optInt("color", 0)
                );
                rescheduled++;
            } catch (Exception e) {
                Log.w(TAG, "恢复闹钟失败: " + e.getMessage());
            }
        }

        // 清理过期条目
        if (expired > 0) cleanExpiredAlarms();

        Log.i(TAG, "重启恢复完成: " + rescheduled + " 个恢复, " + expired + " 个过期");
    }

    // -----------------------------------------------------------
    // 持久化 (SharedPreferences + JSON)
    // -----------------------------------------------------------

    private void persistAlarm(String activityId, String courseName,
                              String classroom, String teacher,
                              long triggerAtMs, long startTimeMs,
                              long endTimeMs, int color) {
        try {
            List<JSONObject> alarms = loadPersistedAlarms();

            // 去重
            Iterator<JSONObject> it = alarms.iterator();
            while (it.hasNext()) {
                if (it.next().optString("activityId").equals(activityId)) {
                    it.remove();
                }
            }

            JSONObject obj = new JSONObject();
            obj.put("activityId", activityId);
            obj.put("courseName", courseName);
            obj.put("classroom", classroom);
            obj.put("teacher", teacher);
            obj.put("triggerAtMs", triggerAtMs);
            obj.put("startTimeMs", startTimeMs);
            obj.put("endTimeMs", endTimeMs);
            obj.put("color", color);
            alarms.add(obj);

            saveAlarmsList(alarms);
        } catch (Exception e) {
            Log.w(TAG, "持久化闹钟失败: " + e.getMessage());
        }
    }

    private void removePersistedAlarm(String activityId) {
        try {
            List<JSONObject> alarms = loadPersistedAlarms();
            alarms.removeIf(a -> a.optString("activityId").equals(activityId));
            saveAlarmsList(alarms);
        } catch (Exception e) {
            // ignore
        }
    }

    private void cleanExpiredAlarms() {
        try {
            long now = System.currentTimeMillis();
            List<JSONObject> alarms = loadPersistedAlarms();
            alarms.removeIf(a -> now >= a.optLong("endTimeMs", 0));
            saveAlarmsList(alarms);
        } catch (Exception e) {
            // ignore
        }
    }

    private List<JSONObject> loadPersistedAlarms() {
        List<JSONObject> result = new ArrayList<>();
        try {
            String json = mPrefs.getString(KEY_ALARMS, "[]");
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                result.add(arr.getJSONObject(i));
            }
        } catch (Exception e) {
            // ignore
        }
        return result;
    }

    private void saveAlarmsList(List<JSONObject> alarms) {
        JSONArray arr = new JSONArray();
        for (JSONObject obj : alarms) {
            arr.put(obj);
        }
        mPrefs.edit().putString(KEY_ALARMS, arr.toString()).apply();
    }

    /** 获取已调度的闹钟数量 */
    public int getScheduledCount() {
        return loadPersistedAlarms().size();
    }
}
