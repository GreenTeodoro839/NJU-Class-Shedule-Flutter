import 'dart:async';
import 'package:shared_preferences/shared_preferences.dart';
import '../widget_data/models/widget_course.dart';
import '../widget_data/models/school_time_template.dart';
import '../widget_data/models/class_period.dart';
import 'fluid_cloud_service.dart';

/// 课前提醒调度器
///
/// 在 App 运行时，定期扫描即将到来的课程，
/// 在设定的提前时间触发流体云通知。
///
/// 典型工作流程:
///   1. App 启动或课表变化时调用 [scheduleForToday]
///   2. 调度器计算今天所有课程的提醒时间
///   3. 使用 Timer 在每个提醒时间点调用 [FluidCloudService.startClassReminder]
///   4. Android 原生层启动前台服务维持倒计时更新
class ClassReminderScheduler {
  final FluidCloudService _fluidCloud;
  final SharedPreferences _prefs;

  // 内部状态
  final List<Timer> _pendingTimers = [];
  final Set<String> _scheduledIds = {};

  // 配置 Key
  static const String _keyEnabled = 'fluid_cloud_enabled';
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

  /// 是否启用流体云课前提醒
  bool get isEnabled => _prefs.getBool(_keyEnabled) ?? false;
  set isEnabled(bool value) => _prefs.setBool(_keyEnabled, value);

  /// 提前多少分钟提醒 (5 / 10 / 15 / 20 / 30)
  int get advanceMinutes => _prefs.getInt(_keyAdvanceMinutes) ?? defaultAdvanceMinutes;
  set advanceMinutes(int value) => _prefs.setInt(_keyAdvanceMinutes, value);

  // -----------------------------------------------------------
  // 调度接口
  // -----------------------------------------------------------

  /// 为今天的课程安排提醒
  ///
  /// [courses]  今天的课程列表 (已过滤到当前周、当天星期)
  /// [template] 学校时间模板
  void scheduleForToday({
    required List<WidgetCourse> courses,
    required SchoolTimeTemplate template,
  }) {
    if (!isEnabled) {
      print('[Scheduler] 流体云提醒未启用');
      return;
    }

    // 取消之前的所有定时器
    cancelAll();

    final now = DateTime.now();
    final advance = Duration(minutes: advanceMinutes);

    print('[Scheduler] 开始调度，共 ${courses.length} 门课，提前 $advanceMinutes 分钟提醒');

    for (final course in courses) {
      final period = course.getTimePeriod(template);
      if (period == null) continue;

      // 将 "HH:mm" 解析为今天的 DateTime
      final startTime = _parseTimeToday(period.startTime);
      final endTime = _parseTimeToday(period.endTime);
      if (startTime == null || endTime == null) continue;

      // 提醒触发时间 = 上课时间 - 提前量
      final triggerTime = startTime.subtract(advance);

      // 已过时间不再提醒（但如果课正在进行中，允许发一个"正在上课"通知）
      if (now.isAfter(endTime)) continue;

      final activityId = 'class_${course.id}_${startTime.millisecondsSinceEpoch}';

      // 如果已过触发时间但课还没结束 → 立即触发
      if (now.isAfter(triggerTime)) {
        _triggerReminder(course, startTime, endTime, activityId);
        continue;
      }

      // 安排定时触发
      final delay = triggerTime.difference(now);
      print('[Scheduler] 安排: ${course.name} @ ${period.startTime}, '
          '将在 ${delay.inMinutes}分${delay.inSeconds % 60}秒后触发');

      final timer = Timer(delay, () {
        _triggerReminder(course, startTime, endTime, activityId);
      });
      _pendingTimers.add(timer);
      _scheduledIds.add(activityId);
    }

    print('[Scheduler] 调度完成，共安排 ${_pendingTimers.length} 个定时提醒');
  }

  /// 取消所有待执行的提醒
  void cancelAll() {
    for (final timer in _pendingTimers) {
      timer.cancel();
    }
    _pendingTimers.clear();
    _scheduledIds.clear();
    _fluidCloud.endAllNotifications();
    print('[Scheduler] 所有提醒已取消');
  }

  /// 取消指定课程的提醒
  void cancelForCourse(String courseId) {
    _scheduledIds.removeWhere((id) => id.contains(courseId));
    _fluidCloud.endNotification(courseId);
  }

  /// 手动为单门课触发提醒（调试/手动触发用）
  Future<void> triggerManually({
    required WidgetCourse course,
    required SchoolTimeTemplate template,
  }) async {
    final period = course.getTimePeriod(template);
    if (period == null) return;

    final startTime = _parseTimeToday(period.startTime);
    final endTime = _parseTimeToday(period.endTime);
    if (startTime == null || endTime == null) return;

    final activityId = 'class_${course.id}_${startTime.millisecondsSinceEpoch}';
    await _triggerReminder(course, startTime, endTime, activityId);
  }

  // -----------------------------------------------------------
  // 内部实现
  // -----------------------------------------------------------

  Future<void> _triggerReminder(
    WidgetCourse course,
    DateTime startTime,
    DateTime endTime,
    String activityId,
  ) async {
    print('[Scheduler] 触发提醒: ${course.name} ($activityId)');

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
      print('[Scheduler] ❌ 通知发送失败: ${course.name}');
    }
  }

  /// 将 "HH:mm" 格式字符串解析为今天的 DateTime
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

  /// 获取当前待触发的提醒数量
  int get pendingCount => _pendingTimers.length;

  /// 获取已调度的活动 ID 列表
  Set<String> get scheduledActivityIds => Set.unmodifiable(_scheduledIds);

  /// 获取当前活跃的通知数量
  Future<int> get activeNotificationCount => _fluidCloud.getActiveCount();
}
