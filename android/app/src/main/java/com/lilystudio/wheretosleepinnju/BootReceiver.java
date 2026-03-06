package com.lilystudio.wheretosleepinnju;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * 设备重启广播接收器
 * <p>
 * Android 设备重启后 AlarmManager 的闹钟会丢失，
 * 此 Receiver 在开机后重新注册所有未过期的课前提醒闹钟。
 * <p>
 * 仅在功能启用时生效。
 */
public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "BootReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;

        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {

            Log.i(TAG, "收到广播: " + action + "，准备恢复闹钟");

            ClassAlarmScheduler scheduler = new ClassAlarmScheduler(context);
            if (scheduler.isEnabled()) {
                scheduler.rescheduleAfterBoot();
            } else {
                Log.i(TAG, "流体云提醒未启用，跳过");
            }
        }
    }
}
