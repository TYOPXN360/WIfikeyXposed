# WiFi万能钥匙 Xposed 模块

WiFi万能钥匙 5.2.62 的 Xposed 模块（兼容 5.2.61），提供本地 SVIP 永久解锁、全模块去广告、底栏/工具栏精简、WiFi 防护等功能。

[![Latest Release](https://img.shields.io/badge/最新版本-v1.7.5--pre1-orange)](https://github.com/TYOPXN360/WIfikeyXposed/releases)
[![Downloads](https://img.shields.io/badge/平台-Android_11%2B-green)](https://github.com/TYOPXN360/WIfikeyXposed/releases)

## ⚠️ 代码生成说明

> **本模块的核心代码（MainHook.kt、TargetResolver.kt、SettingsActivity.kt）已全部 Kotlin 化**。
> 5.2.61 适配采用 DEX 方法签名扫描定位混淆类，未硬编码混淆类名。

## 功能特性

### 核心功能
- **本地 SVIP 永久解锁**：无需订阅，自动解锁所有 SVIP 功能
- **全模块去广告**：移除开屏广告、列表广告、视频广告
- **云控去除**：移除云控配置对功能的影响
- **青少年模式增强**：优化青少年模式体验
- **免 Root 重启**：设置界面一键重启目标应用，无需 Root 权限
- **主页广告气泡屏蔽**：隐藏主页右下角的「签到领现金」浮动广告球
- **禁止自动加速**：连接 WiFi 后跳过 App 自动进入的网络加速步骤（连接成功动画结束后直接关闭连接弹窗）

### 底栏精简
可隐藏底部导航栏中的标签页：
- 附近、视频、福利、消息、网页、守护、我的
- DeepSeek、商城、公交、电影、AI连接、逛逛

### 工具栏精简
- 5.2.62 起首页工具栏改由 RN 渲染（`RnHomesView`），App 不再暴露单项入口，模块也只提供
  「精简工具栏」一个开关：整体隐藏首页工具栏区域
- 原先的垃圾清理 / 手机加速 / 手机降温 / 网络测速 / 网络加速 / 安全检测 / 快看 / 免费小说 /
  游戏中心 / 更多 / 文件碎片 / 抖音优惠 / 好友消息 等 13 个单项开关已移除

### 快捷设置绕过
- **跳过 QS 磁贴引导**：连接 WiFi 时跳过「添加快速设置磁贴」引导弹窗
- **跳过悬浮窗权限引导**：连接 WiFi 时跳过「授予悬浮窗权限」引导弹窗

### WiFi 防护（⚠️ 实验性功能，可能不生效）
- **阻止连接前清除网络**：拦截连接 WiFi 前静默删除 App 自建网络配置的行为
- **阻止先删后加模式**：拦截连接时先删除旧配置再添加新配置的 useDeleteModel 行为
- **阻止失败后清理配置**：拦截连接失败后静默清理 WiFi 网络配置的行为

### 防篡改绕过
- **绕过防篡改检测**：屏蔽 APK 完整性校验，允许安全修改数据层

## 已验证功能

- ✅ 底栏精简功能正常工作
- ✅ 工具栏精简功能正常工作
- ✅ SVIP 解锁功能正常
- ✅ 去广告功能正常
- ✅ 模块设置界面响应流畅
- ✅ 快捷设置绕过正常工作
- ✅ 免 Root 重启正常工作
- ✅ 主页广告气泡屏蔽正常工作
- ✅ 禁止自动加速（5.2.62 真机日志验证）

## 技术信息

- **目标应用**：WiFi万能钥匙 5.2.62 / versionCode 261217 (com.snda.wifilocating)，兼容 5.2.61 / 261211
- **最低系统**：Android 11 (API 30)
- **Xposed API**：libxposed API 102（支持热重载）
- **开发框架**：Android Gradle + Kotlin + Jetpack Compose
- **UI 设计**：Material 3 Dynamic Color
- **目标定位**：TargetResolver 扫描宿主 APK DEX，通过方法签名/结构解析混淆类并做版本级缓存

## 安装说明

1. 从 [Releases](https://github.com/TYOPXN360/WIfikeyXposed/releases/latest) 下载最新 APK
2. 确保设备已安装 LSPosed 框架
3. 安装 APK 并在 LSPosed 管理器中激活本模块
4. 勾选目标应用（WiFi万能钥匙）
5. 强制停止并重新打开目标应用

## 使用方法

1. 打开模块设置界面（在 LSPosed 中点击模块图标，或在桌面找到「无能的钥匙」）
2. 根据需求开启/关闭各项功能开关
3. 某些功能需要重启目标应用才能生效（点击底部「重启应用」按钮）

## 项目结构

```
WIfikeyXposed/
├── app/
│   └── src/main/java/com/ty/wifikeyxposed/
│       ├── MainHook.kt            # 核心 Hook 逻辑
│       ├── TargetResolver.kt      # DEX 签名扫描与目标解析
│       ├── ModuleApp.kt           # XposedService 全局注册
│       └── SettingsActivity.kt     # Jetpack Compose 设置界面
├── build.gradle.kts                # Gradle 构建配置
└── settings.gradle.kts             # 项目设置
```

## 注意事项

- 本模块仅供学习研究使用，请勿用于商业目的
- 部分功能可能会因为应用更新而失效
- WiFi 防护功能为实验性功能，可能不完全生效

## 更新日志

### v1.7.5-pre1（预发布）
- 适配 WiFi万能钥匙 5.2.62 (versionCode 261217)，5.2.61 仍兼容
- 工具栏精简适配 5.2.62：首页工具栏改为 RN 渲染（`RnHomesView`），App 不再暴露单项入口，
  移除 13 个单项开关，只保留「精简工具栏」整体隐藏（`hide_tool_area`）
- 新增「禁止自动加速」：连接 WiFi 后跳过 App 自动进入的网络加速步骤，
  连接成功动画结束后直接关闭连接弹窗（hook `ConnectDialog.x1(Ljava/lang/Long;)V`）
- 复核「跳过 QS 磁贴引导」：静态分析确认 hook 命中 `rq0.a.Rq()`，
  同时覆盖连接前引导（`io0/h0.si`）、连接后引导（`ConnectDialog.x1` → `lp()`）
  与功能页引导（`io0/h0.sc` → `mt()`）三处入口
- TargetResolver：新增 `ConnectDialog` 语义类解析，缓存版本升至 3（旧缓存自动失效重建）

### v1.7.0
- 适配 WiFi万能钥匙 5.2.61 (versionCode 261211)，修复更新后失效的 hook：
  - 青少年模式管理器、VIP 判定/信息、防篡改 Ye()、QS 磁贴、WiFi 静默清理、
    悬浮窗权限、底栏 Enum、我的页面等目标全部通过 DEX 签名扫描重新定位
  - 修复 VIP 信息字段名校验失效：改为拦截 VIPInfo 实现类的 isExpired/isSVIP/分类访问器
  - 修复气泡广告 fetchData → fetchDataIfNecessary
- **不再硬编码混淆类名**：新增 TargetResolver，按方法签名/接口结构定位目标，并按 APK 指纹缓存；
  版本更新时只要签名稳定即可继续工作
- 模块核心逻辑全部改用 Kotlin（MainHook.kt）
- 取消旧的 5.2.29 时代失效 hook：extents 硬编码开关、云控 URI 检查器、movie commonFlags
- 移除已不再需要的「修复启动崩溃（Android 17 专用）」功能及设置项
- 构建链：AGP 9.3.1 / Kotlin 2.3.21 / Gradle 9.5.0，release 构建通过

### v1.6.0
- libxposed API 升级至 102：支持热重载，设置页新增「热重载模块 (免重启)」按钮
- 新增 Android 17 Canary 启动崩溃防护（抢救加载 + native bridge 短路兜底，默认关闭）
- 修复偶发卡死在「正在连接 LSPosed 服务」：服务监听重构为官方架构 + 3 秒超时降级离线模式
- 修复服务恢复后开关不刷新的问题
- 修复「我的」页面模块入口消失（适配 5.2.29 混淆变更）
- 「清除云控配置」按钮移至「去除云控系统」正下方；大标题随滚动折叠
- 构建链升级：AGP 9.3.1 / Kotlin 2.3.21 / Gradle 9.5.0

### v1.5.8
- 重做设置界面展开/折叠过渡动画（ExpandableSection + AnimatedVisibility + 箭头旋转动画）

### v1.5.7
- 修复工具栏隐藏后空白区域问题（隐藏 rnLayout 容器）

### v1.5.6
- 设置界面 4 个区域添加可点击折叠/展开，使用 animateContentSize 过渡动画

### v1.5.5
- 广告横幅隐藏并入「去除内置广告」开关
- 新增「隐藏立即加速按钮」独立开关

### v1.5.4
- 工具栏精简（21 项独立控制）
- 广告横幅屏蔽
- 立即加速按钮控制
- 青少年模式增强
