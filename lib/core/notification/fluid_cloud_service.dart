import 'dart:io';
import 'package:flutter/services.dart';

/// 流体云通知服务
///
/// 通过 MethodChannel 调用 Android 原生层的 Live Update Notification API,
/// 在 ColorOS 16 上自动映射为流体云胶囊/卡片。
///
/// 核心流程:
///   Flutter 调度 → MethodChannel → Android ForegroundService
///     → FluidCloudNotificationManager → 系统通知 → ColorOS 流体云
///
/// 对于非 ColorOS 系统，降级为 Android 标准 ongoing notification。
class FluidCloudService {
  static const MethodChannel _channel =
      MethodChannel('com.wheretosleepinnju/fluid_cloud');

  // 单例
  static final FluidCloudService _instance = FluidCloudService._internal();
  factory FluidCloudService() => _instance;
  FluidCloudService._internal();

  // -----------------------------------------------------------
  // 能力检测
  // -----------------------------------------------------------

  /// 检查当前设备是否支持流体云 / Live Update
  /// 返回 Map:
  ///   - isColorOS: bool       是否为 OPPO/一加/Realme 设备
  ///   - supportsLiveUpdate: bool  是否 Android 16+ (SDK >= 36)
  ///   - sdkVersion: int
  ///   - brand: String
  Future<Map<String, dynamic>> checkSupport() async {
    if (!Platform.isAndroid) {
      return {
        'isColorOS': false,
        'supportsLiveUpdate': false,
        'sdkVersion': 0,
        'brand': Platform.operatingSystem,
      };
    }
    try {
      final result = await _channel.invokeMethod('isFluidCloudSupported');
      return Map<String, dynamic>.from(result);
    } catch (e) {
      print('[FluidCloudService] checkSupport 失败: $e');
      return {
        'isColorOS': false,
        'supportsLiveUpdate': false,
        'sdkVersion': 0,
        'brand': 'unknown',
      };
    }
  }

  /// 是否为 ColorOS 设备（OPPO / 一加 / Realme）
  Future<bool> get isColorOS async {
    final info = await checkSupport();
    return info['isColorOS'] == true;
  }

  // -----------------------------------------------------------
  // 核心 API
  // -----------------------------------------------------------

  /// 启动课前提醒通知（流体云胶囊 + 倒计时）
  ///
  /// [activityId]   唯一标识，格式建议: "class_{courseId}_{startTimeMs}"
  /// [courseName]   课程名称
  /// [classroom]    教室位置（可空）
  /// [teacher]      教师（可空）
  /// [startTimeMs]  开课时间的 Unix 毫秒时间戳
  /// [endTimeMs]    下课时间的 Unix 毫秒时间戳
  /// [color]        课程主题色，HEX 格式如 "#FF5722"（可空）
  Future<bool> startClassReminder({
    required String activityId,
    required String courseName,
    String? classroom,
    String? teacher,
    required int startTimeMs,
    required int endTimeMs,
    String? color,
  }) async {
    if (!Platform.isAndroid) return false;
    try {
      final result = await _channel.invokeMethod('startClassReminder', {
        'activityId': activityId,
        'courseName': courseName,
        'classroom': classroom,
        'teacher': teacher,
        'startTimeMs': startTimeMs,
        'endTimeMs': endTimeMs,
        'color': color,
      });
      return result == true;
    } catch (e) {
      print('[FluidCloudService] startClassReminder 失败: $e');
      return false;
    }
  }

  /// 更新通知状态
  Future<bool> updateNotification({
    required String activityId,
    required String courseName,
    String? classroom,
    required String statusText,
    int? whenMs,
    bool isOngoing = true,
    bool isCountDown = true,
  }) async {
    if (!Platform.isAndroid) return false;
    try {
      final result = await _channel.invokeMethod('updateNotification', {
        'activityId': activityId,
        'courseName': courseName,
        'classroom': classroom,
        'statusText': statusText,
        'whenMs': whenMs ?? 0,
        'isOngoing': isOngoing,
        'isCountDown': isCountDown,
      });
      return result == true;
    } catch (e) {
      print('[FluidCloudService] updateNotification 失败: $e');
      return false;
    }
  }

  /// 结束指定通知
  Future<bool> endNotification(String activityId) async {
    if (!Platform.isAndroid) return false;
    try {
      final result = await _channel.invokeMethod('endNotification', {
        'activityId': activityId,
      });
      return result == true;
    } catch (e) {
      print('[FluidCloudService] endNotification 失败: $e');
      return false;
    }
  }

  /// 结束所有通知
  Future<bool> endAllNotifications() async {
    if (!Platform.isAndroid) return false;
    try {
      final result = await _channel.invokeMethod('endAllNotifications');
      return result == true;
    } catch (e) {
      print('[FluidCloudService] endAllNotifications 失败: $e');
      return false;
    }
  }

  /// 获取当前活跃的通知数量
  Future<int> getActiveCount() async {
    if (!Platform.isAndroid) return 0;
    try {
      final result = await _channel.invokeMethod('getActiveCount');
      return result as int? ?? 0;
    } catch (e) {
      return 0;
    }
  }

  // -----------------------------------------------------------
  // 功能开关（原生层持久化，控制 AlarmManager + 通知）
  // -----------------------------------------------------------

  /// 设置功能开关（原生层）
  /// 关闭时自动取消所有 AlarmManager 闹钟 + 前台服务 + 通知
  Future<bool> setEnabled(bool enabled) async {
    if (!Platform.isAndroid) return false;
    try {
      final result = await _channel.invokeMethod('setFluidCloudEnabled', {
        'enabled': enabled,
      });
      return result == true;
    } catch (e) {
      print('[FluidCloudService] setEnabled 失败: $e');
      return false;
    }
  }

  /// 查询功能开关状态（原生层）
  Future<bool> getEnabled() async {
    if (!Platform.isAndroid) return false;
    try {
      final result = await _channel.invokeMethod('getFluidCloudEnabled');
      return result == true;
    } catch (e) {
      return false;
    }
  }

  // -----------------------------------------------------------
  // AlarmManager 离线调度
  // -----------------------------------------------------------

  /// 批量调度 AlarmManager 闹钟
  /// [alarms] 是 JSON 数组字符串，每项包含:
  ///   activityId, courseName, classroom, teacher,
  ///   triggerAtMs, startTimeMs, endTimeMs, color
  Future<bool> scheduleAlarms(String alarmsJson) async {
    if (!Platform.isAndroid) return false;
    try {
      final result = await _channel.invokeMethod('scheduleAlarms', {
        'alarmsJson': alarmsJson,
      });
      return result == true;
    } catch (e) {
      print('[FluidCloudService] scheduleAlarms 失败: $e');
      return false;
    }
  }

  /// 取消所有 AlarmManager 闹钟 + 前台服务 + 通知
  Future<bool> cancelAllAlarms() async {
    if (!Platform.isAndroid) return false;
    try {
      final result = await _channel.invokeMethod('cancelAllAlarms');
      return result == true;
    } catch (e) {
      print('[FluidCloudService] cancelAllAlarms 失败: $e');
      return false;
    }
  }

  /// 发送一个测试通知（验证通知通道是否正常）
  Future<bool> testNotification() async {
    if (!Platform.isAndroid) return false;
    try {
      print('[FluidCloudService] 发送测试通知...');
      final result = await _channel.invokeMethod('testNotification');
      print('[FluidCloudService] 测试通知结果: $result');
      return result == true;
    } catch (e) {
      print('[FluidCloudService] testNotification 失败: $e');
      return false;
    }
  }
}
