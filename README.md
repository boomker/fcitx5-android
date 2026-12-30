# 天鹅输入法

[English](./README.en.md)

天鹅输入法是基于 [Fcitx5 for Android](https://github.com/fcitx5-android/fcitx5-android) 深度定制的一版 Android 输入法。  
当前主程序应用名为 `天鹅输入法`，主程序包名为 `org.fxboomk.fcitx5.android`。

这个分支重点强化了两条能力：

- 剪贴板能力：把本机剪贴板、其他设备剪贴板、图片/文件剪贴板做成了更完整的一套工作流。
- 预测与扩展能力：保留 Fcitx5 的多输入方案体系，同时增强了 RIME 等插件扩展场景。

## 最近更新

本期涵盖 2026 年 12 月 11 日至 12 月 16 日的 21 个非合并提交。

- **预编辑与候选体验**
  - 新增默认关闭的音节条，覆盖全拼和 18/26 键双拼；点击后按编码顺序确认下一组音节，长编码随光标滚动。
  - 横向候选栏会按可见宽度延后显示双拼符号候选。

- **Lua 插件与日期时间**
  - 插件页可管理、重载内置 Lua 插件并导出源码，也可导入源码覆盖或安装其他 Lua 插件。
  - 日期、时间和时间戳的快捷码与格式选择可分开配置，格式顺序也可调整。

- **语音输入**
  - 语音流程支持暂停、继续和从键盘结束；识别文本可继续翻译或润色，工具栏显示语音波形，录音中断处理也得到改进。
  - 更新内置 JS 语音识别插件和 ASR 模型选择。

## 项目特点

### 1. 更强的剪贴板体系

- 本机、其他设备、图片/文件和关键词分栏管理，支持搜索、分类与独立的历史上限。
- 可从长文本中提取网址、邮箱、号码等内容，单项直接上屏或复制全部；图片和文件尽量保留 URI。
- 最近复制的网址可在浏览器地址栏短暂显示为候选。

### 2. 剪贴板同步插件

- 支持 OneClip、ClipCascade 和 SyncClipboard，同步文本、图片与文件，并可拉取或手动推送。
- 提供断线重连、同步过滤、文件保存目录和后台运行控制。

### 3. 预测与输入方案扩展

- 保留 Fcitx5 多输入方案框架，内置拼音、双拼、五笔等中文输入方式。
- 自定义双拼方案可单独编辑映射、布局和学习数据，并使用邻键纠错；[首道双拼示例](./samples/user-config/shuangpin/shoudao.ini)可直接导入。
- 默认关闭的音节条支持全拼及 18/26 键双拼，点击后按序确认下一组音节。英文候选和长词选择见[双拼指南](./SHUANGPIN_18_KEYS.md#英文候选与长词提示)。

### 4. 键盘布局与 popup 配置分享

- 可编辑键位、按键宽度、手势和 popup，并通过二维码、JSON 或 ZIP 分享多套布局与预设。
- 18 键布局的按键和输入方式说明见[指南](./SHUANGPIN_18_KEYS.md)。
- 18 键双拼中，长按候选后松开，可在菜单中置顶或取消置顶。置顶只对相同的双拼方案、按键分组和输入序列生效。
- 26 键全拼和双拼也可长按候选，选择“置顶该候选”或“取消置顶”。置顶按方案和输入编码独立保存，与 18 键互不影响。
- 对已有或导入的自定义词组，“取消置顶”只标记当前方案和编码下的这条词组。同名的自然候选仍可出现，原词组和顺序保持不变。要编辑或删除词组，请前往设置中的“自定义词组”。

### 5. 工具栏与界面可定制性

- 可定制工具栏按钮、图标、键盘高度和键盘配列，候选栏会按可用空间自适应。
- 设置搜索支持跨页面定位；应用语言可跟随系统或固定选择。

### 6. 应用内更新与版本获取

- 关于页可检查 GitHub 正式版更新，下载适配当前应用和设备的 APK 后由用户确认安装。
- 本地和 CI 版本号包含日期与提交短哈希，方便定位构建来源。

### 7. 主题多选切换

- 亮色和暗色模式可分别保存多个主题并快速切换，也支持主题分享与导入。
- 可分别设置按键与图标主题，并自定义键盘背景、模糊、透明度和圆角。

### 8. 保持 Fcitx5 的插件化结构

- 继续集成 RIME、Anthy、Chewing 等输入法和功能插件；RIME 支持独立数据目录的创建、切换与导入部署。
- Lua 管理页支持管理内置插件、导出源码、导入源码覆盖和安装其他插件，详见 [Lua 插件指南](./docs/LUA_PLUGINS.md)。

### 9. JS 插件与 AI 助手

- AI Assistant 以 JS 应用插件运行，可用于问答、翻译和润色，并可配置服务商与模型。
- 语音输入可选择 AIDL 或 JS 识别服务；录音流程支持暂停、继续、键盘结束及对识别文本的翻译或润色。

### 10. 符号面板与浮动键盘

- 符号、表情和颜文字支持自定义目录、搜索与导入导出；分组栏可放在底部或左侧。
- 分体键盘与浮动键盘可分别配置，旋转屏幕后保留当前配列和尺寸。

## 支持的输入方案

- English
- 中文
  - 拼音 / 双拼 / 五笔
  - 注音
  - 粤拼
  - Chewing（酷音）
- Vietnamese
- Japanese
- Korean
- Sinhala
- Thai
- RIME 自定义输入方案

## 下载

- GitHub Releases:
  [https://github.com/boomker/fcitx5-android/releases](https://github.com/boomker/fcitx5-android/releases)

如果你只想体验当前维护版本，优先使用 Releases 页面中的正式包。

如果已经安装主程序，也可以在应用内通过“关于 -> 检查更新”直接下载并安装最新正式包。

## 构建

### 依赖

- Android SDK Platform 37 / Build-Tools 36.1.0
- Android NDK 28.0.13004108
- CMake 3.31.6
- `extra-cmake-modules`
- `gettext`

仓库使用 Gradle 9.9.3 Wrapper，compileSdk 为 37，targetSdk 为 36。

当前应用最低支持 Android 7.0（API 24）。

### 初始化仓库

```sh
git clone git@github.com:boomker/fcitx5-android.git
cd fcitx5-android
git submodule update --init --recursive
```

### 本地构建

```sh
./gradlew assembleDebug
```

如果要单独构建剪贴板同步插件：

```sh
./gradlew :plugin:clipboard-sync:assembleRelease
```

如需重建内置中文语言模型，可参考 [`scripts/libime-lm/README.md`](./scripts/libime-lm/README.md)。

构建任务已兼容 Gradle 10 的任务 DSL，并串行化共享 CMake 构建树的 native install 任务，开启配置缓存时更稳定。

## 适合谁

- 希望在 Android 上使用 Fcitx5 体系输入法的人。
- 需要 RIME、多输入方案切换的人。
- 需要手机与桌面端双向同步剪贴板的人。
- 需要把图片、文件、链接等内容也纳入输入法剪贴板工作流的人。

## 致谢

- 原始项目：
  [fcitx5-android/fcitx5-android](https://github.com/fcitx5-android/fcitx5-android)
- 分支与功能增强参考：
  [fxliang/fcitx5-android](https://github.com/fxliang/fcitx5-android)
- Fcitx5 / libime / fcitx5-chinese-addons / RIME 等上游项目贡献者
