import 'dart:io';
import 'package:flutter/material.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../../core/notification/fluid_cloud_service.dart';
import '../../core/notification/class_reminder_scheduler.dart';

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

  static const List<int> _advanceOptions = [5, 10, 15, 20, 30];

  @override
  void initState() {
    super.initState();
    _loadSettings();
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

    // 原生层: 开启/关闭，关闭时自动清除所有闹钟+服务+通知
    await scheduler.setEnabled(value);

    setState(() {
      _enabled = value;
    });
  }

  Future<void> _setAdvanceMinutes(int minutes) async {
    final prefs = await SharedPreferences.getInstance();
    final scheduler = ClassReminderScheduler(prefs: prefs);
    scheduler.advanceMinutes = minutes;

    setState(() {
      _advanceMinutes = minutes;
    });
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
                  // 功能说明卡片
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

                  // 设备信息
                  _buildDeviceInfo(theme),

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
