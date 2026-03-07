import 'dart:convert';
import 'dart:io';
import 'package:flutter/material.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../../core/notification/fluid_cloud_service.dart';
import '../../core/notification/class_reminder_scheduler.dart';
import '../../core/widget_data/models/widget_course.dart';
import '../../core/widget_data/models/school_time_template.dart';
import '../../Models/CourseModel.dart';
import '../../Utils/States/MainState.dart';
import 'package:scoped_model/scoped_model.dart';

/// 流体云课前提醒设置页面
class FluidCloudSettingsView extends StatefulWidget {
  const FluidCloudSettingsView({Key? key}) : super(key: key);

  @override
  _FluidCloudSettingsViewState createState() => _FluidCloudSettingsViewState();
}

class _FluidCloudSettingsViewState extends State<FluidCloudSettingsView> {
  bool _enabled = false;
  int _advanceMinutes = 15;
  Map<String, dynamic>? _supportInfo;
  int _activeCount = 0;
  bool _loading = true;
  String _debugLog = '';

  static const List<int> _advanceOptions = [5, 10, 15, 20, 30];

  @override
  void initState() {
    super.initState();
    _loadSettings();
  }

  void _log(String msg) {
    print('[FluidCloudSettings] $msg');
    setState(() {
      _debugLog += '$msg\n';
    });
  }

  Future<void> _loadSettings() async {
    final prefs = await SharedPreferences.getInstance();
    final scheduler = ClassReminderScheduler(prefs: prefs);
    final fluidCloud = FluidCloudService();

    final support = await fluidCloud.checkSupport();
    final count = await fluidCloud.getActiveCount();
    final enabled = await scheduler.getEnabled();

    setState(() {
      _enabled = enabled;
      _advanceMinutes = scheduler.advanceMinutes;
      _supportInfo = support;
      _activeCount = count;
      _loading = false;
    });
  }

  Future<void> _setEnabled(bool value) async {
    final prefs = await SharedPreferences.getInstance();
    final scheduler = ClassReminderScheduler(prefs: prefs);

    _log('开关切换: $value');

    // 原生层: 开启/关闭，关闭时自动清除所有闹钟+服务+通知
    await scheduler.setEnabled(value);

    // 开启时立刻调度今天的课程（不等回到课表页）
    if (value) {
      _log('立即调度今天的课程...');
      await _scheduleNow(scheduler);
    }

    final count = await FluidCloudService().getActiveCount();

    setState(() {
      _enabled = value;
      _activeCount = count;
    });
  }

  /// 读取今天的课程并立即调度
  Future<void> _scheduleNow(ClassReminderScheduler scheduler) async {
    try {
      final prefs = await SharedPreferences.getInstance();
      final tableId = prefs.getInt('tableId') ?? 1;
      final currentWeek = prefs.getInt('weekIndex') ?? 1;

      _log('课表ID: $tableId, 当前周: $currentWeek');

      final courseProvider = CourseProvider();
      final allCoursesMap = await courseProvider.getAllCourses(tableId);
      _log('课程总数: ${allCoursesMap.length}');

      final todayWeekDay = DateTime.now().weekday;
      _log('今天星期: $todayWeekDay');

      final List<WidgetCourse> todayCourses = [];

      for (final courseMap in allCoursesMap) {
        final course = Course.fromMap(courseMap as Map<String, dynamic>);
        _log('  课程: ${course.name}, weekTime=${course.weekTime}, '
            'startTime=${course.startTime}, weeks=${course.weeks}');

        if (course.weekTime != todayWeekDay) {
          _log('    → 跳过（weekTime不匹配: ${course.weekTime} != $todayWeekDay）');
          continue;
        }

        final weeksStr = course.weeks ?? '[]';
        List<int> weeksList = [];
        try {
          final decoded = (weeksStr.startsWith('['))
              ? List<dynamic>.from(jsonDecode(weeksStr))
              : <dynamic>[];
          weeksList = decoded.map((e) => e as int).toList();
        } catch (e) {
          _log('    → weeks 解析失败: $e');
        }

        if (!weeksList.contains(currentWeek)) {
          _log('    → 跳过（当前周 $currentWeek 不在 $weeksList 中）');
          continue;
        }

        _log('    → ✅ 匹配今天');
        todayCourses.add(WidgetCourse.fromCourse(courseMap, 'nju'));
      }

      _log('今日课程数: ${todayCourses.length}');

      if (todayCourses.isEmpty) {
        _log('没有今日课程，无需调度');
        return;
      }

      // 调度
      await scheduler.scheduleForToday(
        courses: todayCourses,
        template: SchoolTimeTemplate.nanjingUniversity,
      );
      _log('✅ 调度完成');
    } catch (e, st) {
      _log('❌ 调度失败: $e\n$st');
    }
  }

  Future<void> _setAdvanceMinutes(int minutes) async {
    final prefs = await SharedPreferences.getInstance();
    final scheduler = ClassReminderScheduler(prefs: prefs);
    scheduler.advanceMinutes = minutes;

    // 更改提前时间后重新调度
    if (_enabled) {
      _log('提前时间改为 $minutes 分钟，重新调度...');
      await _scheduleNow(scheduler);
    }

    setState(() {
      _advanceMinutes = minutes;
    });
  }

  Future<void> _testNotification() async {
    _log('发送测试通知...');
    final ok = await FluidCloudService().testNotification();
    _log('测试通知结果: $ok');
    if (ok) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(content: Text('测试通知已发出，请检查状态栏')),
      );
    } else {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(content: Text('测试通知发送失败，请检查通知权限')),
      );
    }
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);

    return Scaffold(
      appBar: AppBar(
        title: const Text('流体云课前提醒'),
      ),
      body: _loading
          ? const Center(child: CircularProgressIndicator())
          : SingleChildScrollView(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  _buildInfoCard(theme),

                  // 开关
                  SwitchListTile(
                    title: const Text('启用课前提醒'),
                    subtitle: Text(_enabled ? '上课前在状态栏显示倒计时胶囊' : '关闭后不再显示课前通知'),
                    value: _enabled,
                    onChanged: _setEnabled,
                  ),

                  const Divider(),

                  // 提前时间选择
                  ListTile(
                    title: const Text('提前提醒时间'),
                    subtitle: Text('上课前 $_advanceMinutes 分钟开始提醒'),
                    enabled: _enabled,
                  ),
                  if (_enabled)
                    Padding(
                      padding: const EdgeInsets.symmetric(horizontal: 16.0),
                      child: Wrap(
                        spacing: 8,
                        children: _advanceOptions.map((min) {
                          final selected = min == _advanceMinutes;
                          return ChoiceChip(
                            label: Text('$min 分钟'),
                            selected: selected,
                            onSelected: (_) => _setAdvanceMinutes(min),
                          );
                        }).toList(),
                      ),
                    ),

                  const SizedBox(height: 16),
                  const Divider(),

                  // 测试按钮
                  ListTile(
                    title: const Text('发送测试通知'),
                    subtitle: const Text('立即发一个通知，验证功能是否正常'),
                    trailing: ElevatedButton(
                      onPressed: _testNotification,
                      child: const Text('测试'),
                    ),
                  ),

                  const Divider(),

                  // 设备信息
                  _buildDeviceInfo(theme),

                  // 调试日志
                  if (_debugLog.isNotEmpty) ...[
                    const SizedBox(height: 16),
                    const Divider(),
                    Padding(
                      padding: const EdgeInsets.all(16),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Row(
                            mainAxisAlignment: MainAxisAlignment.spaceBetween,
                            children: [
                              Text('调试日志', style: theme.textTheme.titleSmall),
                              TextButton(
                                onPressed: () => setState(() => _debugLog = ''),
                                child: const Text('清除'),
                              ),
                            ],
                          ),
                          const SizedBox(height: 4),
                          Container(
                            width: double.infinity,
                            padding: const EdgeInsets.all(8),
                            decoration: BoxDecoration(
                              color: Colors.grey.shade100,
                              borderRadius: BorderRadius.circular(8),
                            ),
                            child: SelectableText(
                              _debugLog,
                              style: const TextStyle(
                                fontFamily: 'monospace',
                                fontSize: 11,
                              ),
                            ),
                          ),
                        ],
                      ),
                    ),
                  ],

                  const SizedBox(height: 24),
                ],
              ),
            ),
    );
  }

  Widget _buildInfoCard(ThemeData theme) {
    final isColorOS = _supportInfo?['isColorOS'] == true;

    return Card(
      margin: const EdgeInsets.all(16),
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(
                  isColorOS ? Icons.cloud : Icons.notifications_active,
                  color: theme.colorScheme.primary,
                ),
                const SizedBox(width: 8),
                Text(
                  isColorOS ? '流体云通知' : '课前通知',
                  style: theme.textTheme.titleMedium?.copyWith(
                    fontWeight: FontWeight.bold,
                  ),
                ),
              ],
            ),
            const SizedBox(height: 8),
            Text(
              isColorOS
                  ? '在 ColorOS 上，课前提醒会以流体云胶囊的形式显示在状态栏，'
                    '展开可查看教室、教师等详情。课程开始后自动切换为"上课中"，'
                    '课程结束后自动消失。'
                  : '课前提醒会以常驻通知的形式显示在状态栏，'
                    '包含课程名称、教室、倒计时等信息。',
              style: theme.textTheme.bodyMedium?.copyWith(
                color: theme.textTheme.bodySmall?.color,
              ),
            ),
            if (_enabled && _activeCount > 0) ...[
              const SizedBox(height: 8),
              Text(
                '当前有 $_activeCount 个活跃通知',
                style: theme.textTheme.bodySmall?.copyWith(
                  color: theme.colorScheme.primary,
                ),
              ),
            ],
          ],
        ),
      ),
    );
  }

  Widget _buildDeviceInfo(ThemeData theme) {
    if (_supportInfo == null) return const SizedBox.shrink();

    final isColorOS = _supportInfo!['isColorOS'] == true;
    final supportsLiveUpdate = _supportInfo!['supportsLiveUpdate'] == true;
    final brand = _supportInfo!['brand'] ?? 'Unknown';
    final sdk = _supportInfo!['sdkVersion'] ?? 0;

    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 16),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text('设备信息', style: theme.textTheme.titleSmall),
          const SizedBox(height: 8),
          _infoRow('品牌', brand.toString()),
          _infoRow('Android SDK', sdk.toString()),
          _infoRow('ColorOS 设备', isColorOS ? '是' : '否'),
          _infoRow('Live Update 支持', supportsLiveUpdate ? '支持 (Android 16+)' : '不支持 (降级为标准通知)'),
        ],
      ),
    );
  }

  Widget _infoRow(String label, String value) {
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 2),
      child: Row(
        children: [
          SizedBox(
            width: 120,
            child: Text(label, style: const TextStyle(color: Colors.grey)),
          ),
          Expanded(child: Text(value)),
        ],
      ),
    );
  }
}
