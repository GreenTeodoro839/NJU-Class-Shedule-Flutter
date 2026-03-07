import 'dart:async';
import 'dart:convert';
import 'package:shared_preferences/shared_preferences.dart';
import '../widget_data/models/widget_course.dart';
import '../widget_data/models/school_time_template.dart';
import '../widget_data/models/class_period.dart';
import 'fluid_cloud_service.dart';

/// 课前提醒调度器
///
/// 双重调度策略:
///   1. Dart Timer（前台精确触发）: App 运行时用 Timer 到点发通知
///   2. AlarmManager（离线兜底）: App 被杀 / 不在前台时由系统唤醒 BroadcastReceiver
///
/// 功能开关:
///   启用/关闭的单一来源是原生层 SharedPreferences（通过 FluidCloudService.setEnabled）。
///   关闭时原生层自动清除: 所有 AlarmManager 闹钟 + ForegroundService + 通知。
///   Dart 层同步清除: 所有 Timer。
class ClassReminderScheduler {
  final FluidCloudService _fluidCloud;
  final SharedPreferences _prefs;

  // 内部状态
  final List<Timer> _pendingTimers = [];
  final Set<String> _scheduledIds = {};

  // 配置 Key（Dart 层只管 UI 偏好，开关状态以原生层为准）
  static const String _keyAdvanceMinutes = 'fluid_cloud_advance_minutes';

  // 默认值
  static const int defaultAdvanceMinutes = 15;

  // 单例
  static ClassReminderScheduler? _instance;

  factory ClassReminderScheduler({
    FluidCloudService? fluidCloud,
    required SharedPreferences prefs,
  }) {
    _instance ??= ClassReminderScheduler._internal(
      fluidCloud: fluidCloud ?? FluidCloudService(),
      prefs: prefs,
    );
    return _instance!;
  }

  ClassReminderScheduler._internal({
    required FluidCloudService fluidCloud,
    required SharedPreferences prefs,
  })  : _fluidCloud = fluidCloud,
        _prefs = prefs;

  // -----------------------------------------------------------
  // 用户配置
  // -----------------------------------------------------------

  /// 是否启用（读取原生层状态）
  Future<bool> getEnabled() => _fluidCloud.getEnabled();

  /// 设置启用/关闭
  /// 关闭时: 原生层清除所有闹钟+服务+通知，Dart 层清除所有 Timer
  Future<void> setEnabled(bool value) async {
    await _fluidCloud.setEnabled(value);
    if (!value) {
      _cancelAllTimers();
    }
  }

  /// 提前多少分钟提醒 (5 / 10 / 15 / 20 / 30)
  int get advanceMinutes => _prefs.getInt(_keyAdvanceMinutes) ?? defaultAdvanceMinutes;
  set advanceMinutes(int value) => _prefs.setInt(_keyAdvanceMinutes, value);

  // -----------------------------------------------------------
  // 调度接口
  // -----------------------------------------------------------

  /// 为今天的课程安排提醒（Timer + AlarmManager 双重调度）
  ///
  /// [courses]  今天的课程列表 (已过滤到当前周、当天星期)
  /// [template] 学校时间模板
  Future<void> scheduleForToday({
    required List<WidgetCourse> courses,
    required SchoolTimeTemplate template,
  }) async {
    final enabled = await getEnabled();
    if (!enabled) {
      print('[Scheduler] 流体云提醒未启用');
      return;
    }

    // 取消之前的所有 Dart Timer
    _cancelAllTimers();

    final now = DateTime.now();
    final advance = Duration(minutes: advanceMinutes);

    print('[Scheduler] 开始调度，共 ${courses.length} 门课，提前 $advanceMinutes 分钟提醒');

    // 收集所有需要调度的闹钟数据（给 AlarmManager）
    final List<Map<String, dynamic>> alarmBatch = [];

    for (final course in courses) {
      final period = course.getTimePeriod(template);
      if (period == null) {
        print('[Scheduler] ⚠️ ${course.name}: getTimePeriod 返回 null '
            '(startPeriod=${course.startPeriod}, periodCount=${course.periodCount})');
        continue;
      }

      final startTime = _parseTimeToday(period.startTime);
      final endTime = _parseTimeToday(period.endTime);
      if (startTime == null || endTime == null) {
        print('[Scheduler] ⚠️ ${course.name}: 时间解析失败 '
            '(${period.startTime} → $startTime, ${period.endTime} → $endTime)');
        continue;
      }

      // 已结束的课跳过
      if (now.isAfter(endTime)) {
        print('[Scheduler] 跳过已结束: ${course.name} (endTime=$endTime)');
        continue;
      }

      final triggerTime = startTime.subtract(advance);
      final activityId = 'class_${course.id}_${startTime.millisecondsSinceEpoch}';
      final colorHex = course.color != null ? '#${course.color}' : null;

      print('[Scheduler] 课程: ${course.name}'
          ' | 上课=${period.startTime} 下课=${period.endTime}'
          ' | 触发时间=$triggerTime'
          ' | 现在=$now'
          ' | 已过触发=${now.isAfter(triggerTime)}');

      // ---- Dart Timer（前台精确触发）----
      if (now.isAfter(triggerTime)) {
        // 已过触发时间但课还没结束 → 立即触发
        _triggerReminder(course, startTime, endTime, activityId);
      } else {
        final delay = triggerTime.difference(now);
        print('[Scheduler] Timer: ${course.name} @ ${period.startTime}, '
            '${delay.inMinutes}分${delay.inSeconds % 60}秒后');
        final timer = Timer(delay, () {
          _triggerReminder(course, startTime, endTime, activityId);
        });
        _pendingTimers.add(timer);
      }
      _scheduledIds.add(activityId);

      // ---- AlarmManager 数据（离线兜底）----
      // 只调度未来的闹钟
      if (triggerTime.isAfter(now)) {
        alarmBatch.add({
          'activityId': activityId,
          'courseName': course.name,
          'classroom': course.classroom,
          'teacher': course.teacher,
          'triggerAtMs': triggerTime.millisecondsSinceEpoch,
          'startTimeMs': startTime.millisecondsSinceEpoch,
          'endTimeMs': endTime.millisecondsSinceEpoch,
          'color': 0, // AlarmManager 用 int color，这里先传 0
        });
      }
    }

    // 批量注册 AlarmManager 闹钟
    if (alarmBatch.isNotEmpty) {
      final json = jsonEncode(alarmBatch);
      print('[Scheduler] AlarmManager 批量数据: $json');
      final ok = await _fluidCloud.scheduleAlarms(json);
      print('[Scheduler] AlarmManager 批量调度: ${alarmBatch.length} 个, 结果=$ok');
    } else {
      print('[Scheduler] 没有需要 AlarmManager 调度的闹钟（所有课程已过触发时间或已触发）');
    }

    print('[Scheduler] 调度完成: ${_pendingTimers.length} Timer + ${alarmBatch.length} Alarm');
  }

  /// 完全取消所有提醒（Timer + AlarmManager + 通知）
  Future<void> cancelAll() async {
    _cancelAllTimers();
    await _fluidCloud.cancelAllAlarms();
    print('[Scheduler] 所有提醒已取消 (Timer + Alarm + 通知)');
  }

  // -----------------------------------------------------------
  // 内部实现
  // -----------------------------------------------------------

  void _cancelAllTimers() {
    for (final timer in _pendingTimers) {
      timer.cancel();
    }
    _pendingTimers.clear();
    _scheduledIds.clear();
  }

  Future<void> _triggerReminder(
    WidgetCourse course,
    DateTime startTime,
    DateTime endTime,
    String activityId,
  ) async {
    print('[Scheduler] 🔔 触发提醒: ${course.name} ($activityId)');
    print('[Scheduler]   startTimeMs=${startTime.millisecondsSinceEpoch}'
        ' endTimeMs=${endTime.millisecondsSinceEpoch}'
        ' color=${course.color}');

    try {
      final success = await _fluidCloud.startClassReminder(
        activityId: activityId,
        courseName: course.name,
        classroom: course.classroom,
        teacher: course.teacher,
        startTimeMs: startTime.millisecondsSinceEpoch,
        endTimeMs: endTime.millisecondsSinceEpoch,
        color: course.color != null ? '#${course.color}' : null,
      );

      if (success) {
        print('[Scheduler] ✅ 通知已发出: ${course.name}');
      } else {
        print('[Scheduler] ❌ 通知返回 false: ${course.name}');
      }
    } catch (e, st) {
      print('[Scheduler] ❌ 通知异常: $e');
      print('[Scheduler] StackTrace: $st');
    }
  }

  DateTime? _parseTimeToday(String timeStr) {
    try {
      final parts = timeStr.split(':');
      if (parts.length < 2) return null;
      final now = DateTime.now();
      return DateTime(
        now.year, now.month, now.day,
        int.parse(parts[0]),
        int.parse(parts[1]),
      );
    } catch (e) {
      print('[Scheduler] 时间解析失败: $timeStr → $e');
      return null;
    }
  }

  // -----------------------------------------------------------
  // 状态查询
  // -----------------------------------------------------------

  int get pendingCount => _pendingTimers.length;
  Set<String> get scheduledActivityIds => Set.unmodifiable(_scheduledIds);
  Future<int> get activeNotificationCount => _fluidCloud.getActiveCount();
}
