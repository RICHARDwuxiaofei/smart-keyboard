# 智能输入法数据辅助增强项目进度

## 项目目标

基于 `fcitx5-android` 做纯 Kotlin/Java 层增强（不修改 C++ 底层，不动拼音/RIME/Fcitx 内核），为老旧系统、企业内网控制台、全屏业务软件、无障碍场景提供输入法内闭环辅助能力：

1. 键盘手势触发（空格长按截图 OCR / 句号长按手动问答）。
2. `MediaProjection` 捕获单帧屏幕（兼容 Android 9~16 前台服务要求，自动裁剪底部软键盘区域）。
3. Google ML Kit 中文离线 OCR 提取屏幕文字（图像不上传云端）。
4. 优先查询本地企业知识库（Room `@Fts4` + LIKE + 中文子串/2-gram 精排 `LocalSkillMatcher`）。
5. 本地未命中时调用 OpenAI / Anthropic 兼容大模型 API（共享 OkHttp 连接池 + SSE 流式实时输出 + 非流式自动回落 + 回显检测自动重试）。
6. 自动唤醒 `KawaiiBarStateMachine` 将结果显示在候选栏第 1 项（同时覆盖横排候选栏、展开候选窗索引偏移与物理键盘浮动候选窗），长文本在主题适配的内联面板预览并同步写入剪贴板。
7. 用户点击候选栏第 1 项后通过 `SmoothTextInjector` 以 80~130ms 随机间隔按 Unicode code point 逐字平滑上屏。
8. 键盘双指下滑手势触发 `panicReset()` 快速重置。

## 当前完成状态（已完成修复、真机验证与重构）

### 核心模块架构 (`org.fcitx.fcitx5.android.extension.ai`)

- `AiConfigStore.kt` / `AiTriggerMode.kt`：配置存储与模式定义（支持启用开关、截图/手动模式、本地知识库优先、SSE 流式开关、Panic 重置录屏策略）。
- `ScreenCaptureForegroundService.kt` / `ScreenCapturePermissionActivity.kt` / `AiMediaProjectionStore.kt` / `ScreenCaptureOcrPipeline.kt`：Android 9~16 兼容的单帧屏幕捕获、键盘区域裁剪、空帧跳过与超时保护、ML Kit 中文离线 OCR。
- `LocalSkillDatabase.kt` / `LocalSkillMatcher.kt` / `SkillImportManager.kt`：Room 本地知识库、中文 OCR 抗噪精排匹配器、JSON/TXT 多格式导入管理器。
- `AsyncLlmClient.kt`：共享连接池、OpenAI/Anthropic 自动协议识别与端点归一化、SSE 流式解析、非流式降级、`kotlinx.serialization.json` 编解码与结构化错误摘要。
- `AiAnswerResolver.kt`：纯 Kotlin 可单元测试求解管线（本地优先短路 -> 云端流式 -> 回显检测单次重试）。
- `SmoothTextInjector.kt`：Unicode 代理对安全拆分、80~130ms 随机间隔逐字 `commitText()` 上屏器。
- `AiCandidateOverlay.kt` / `AiInlinePanel.kt` / `AiManualInputPanel.kt` / `AiKeyboardPanels.kt`：响应式状态与独立封装的键盘面板 UI 组件（完整适配深浅色主题，低侵入接入 `InputView`）。
- `DataAssistanceCoordinator.kt`：输入法服务侧统一生命周期与手势/请求/注入/重置协调器（随 `FcitxInputMethodService.onDestroy()` 安全释放）。
- `AiSettingsActivity.kt` / `AiDebugLog.kt` / `AiDebugLogActivity.kt`：完整设置页（含本地 Skill 导入/计数/检索测试、API 连通性测试）与脱敏轮转运行日志页。

### 关键修复清单

1. 修复了此前未提交改动删除 OCR/MediaProjection/本地知识库/候选栏叠加导致的闭环断裂。
2. 修复了 `KawaiiBarStateMachine` 空闲态不监听 `AiCandidateOverlay` 导致候选栏第 1 项不显示的致命死锁。
3. 修复了手动输入栏强行劫持按键导致无法使用 Fcitx5 中文拼音的问题，改为在 `FcitxInputMethodService` 提交层干净路由，完整支持中文拼音选词且零污染目标输入框。
4. 修复了 `AiInlinePanel` 亮暗配色写反与 `InputView` 展开/收起面板未重算键盘高度及水平约束异常问题。
5. 修复了 `HorizontalCandidateComponent` 后台线程刷新与展开候选窗索引偏移问题，同步修复 `CandidatesView` 仅在物理键盘浮动模式下展示（虚拟键盘模式不再误显）。
6. 修复了 `BaseKeyboard` 双指下滑重复触发与触发后未向子按键补发 `ACTION_CANCEL` 的问题。
7. 修复了 `SmoothTextInjector` 按 UTF-16 `Char` 拆分导致 Emoji 乱码以及延迟区间偏离 80~130ms 的问题。
8. 升级 JSON 编解码为 `kotlinx.serialization.json`，解除 JVM 单元测试对 Android `org.json` stub 的依赖。

## 本地构建说明

本机使用 Android Studio JBR (JDK 21) 与仓库 `tools/` 下的本地 `ECM`/`gettext-tools`/`zstd` 工具链构建 `arm64-v8a` Debug 包：

```powershell
$env:JAVA_HOME='C:\Program Files\Android\Android Studio\jbr'
$env:ECM_DIR='D:\CODE\keybord\fcitx5-android\tools\ecm-install\share\ECM\cmake'
$env:CMAKE_PREFIX_PATH='D:\CODE\keybord\fcitx5-android\tools\ecm-install'
$env:PATH="$env:JAVA_HOME\bin;D:\CODE\keybord\fcitx5-android\tools\gettext-tools\ucrt64\bin;D:\CODE\keybord\fcitx5-android\tools\zstd-v1.5.7-win64\zstd-v1.5.7-win64;$env:PATH"
$env:NDK_VERSION='28.2.13676358'
$env:BUILD_ABI='arm64-v8a'
.\gradlew.bat :app:testDebugUnitTest --tests "org.fcitx.fcitx5.android.extension.ai.*" :app:assembleDebug
```
