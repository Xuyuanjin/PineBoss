# PineBoss

PineBoss 是面向 BOSS 直聘 Android 客户端的 LSPosed 模块，在原有消息页添加会话批量管理和 AI 坐席。

[下载 PineBoss 2.4](https://github.com/Xuyuanjin/PineBoss/releases/tag/v2.4) · [中文使用指南](docs/guide.zh-CN.md)

## 功能

| 功能 | 使用方式 |
| --- | --- |
| 选择删除 | 在「消息 → 全部」点「选择删除」，直接勾选原列表中的会话，再点「删除」核对数量。 |
| 清空会话 | 点「清空」，或在选择模式中点「全选删除」。模块扫描列表，确认后逐条调用 BOSS 原生删除流程。无法区分的重复条目会跳过。 |
| 暂停与继续 | 扫描或删除期间点「停止」暂停。扫描暂停后可以选择「删除已检查」，并在确认框查看本次删除数量。 |
| AI 回复草稿 | 打开聊天，选择「AI 坐席 → 生成回复草稿」。生成的文字填入输入框，由用户检查并发送。 |
| 自动回复 | 可单独开启当前会话自动回复，或在设置中额外开启「全部消息自动回复」。全会话模式依赖 BOSS 消息列表保持前台，并尝试处理能识别的新未读文字消息。 |
| 模拟对话 | 在设置页用自填测试文本与模型对话，用于检查模型配置和回复风格。 |

## 预览

![PineBoss 消息管理和 AI 坐席设置预览](docs/images/overview.png)

界面示意，使用模拟会话和示例配置。

## 安装

1. 准备 Android 10 或更新版本的设备，启用支持 LSPosed API 102 的运行环境。Android 10 是 APK 声明的最低版本，具体兼容性取决于设备、LSPosed 和 BOSS 客户端版本。
2. 从发布页下载并安装 `PineBoss.apk`。也可以按下方步骤自行构建。
3. 在 LSPosed Manager 的「模块」中启用 PineBoss，将作用域设为 BOSS 直聘（`com.hpbr.bosszhipin`）。如已启用旧版模块，请先结束正在执行的操作，再禁用旧模块，避免重复加载。
4. 停止并重新打开 BOSS 直聘。若首次启用后控件没有显示，重启手机后再进入「消息 → 全部」。PineBoss 的设置入口在 BOSS 的「AI 坐席」中。

批量删除会实际调用 BOSS 的原生「删除消息」及确认流程。请在模块确认框核对删除范围和数量。

## AI 配置

1. 从 BOSS 消息页进入「AI 坐席」。在「API 配置」选择或新增一套配置。
2. 填写厂商名称、模型 ID、API Key 和支持 Chat Completions 的 HTTPS API 地址。可以填写基址 `https://api.example.com/v1`，也可以填写完整的 `https://api.example.com/v1/chat/completions`。示例域名仅用于说明格式。
3. 按需填写坐席角色、回复规则和禁止事项。点「测试连接」验证地址、模型和 Key，再保存该配置。可用「模拟对话」验证回复风格。
4. 如需自动回复，先开启「允许自动回复」，再从聊天页的「AI 坐席」中开启当前会话。需要在消息列表识别新未读消息时，再启用「全部消息自动回复」。

### 已知问题

- 2.4 中，开启会话自动回复时已经显示的入站消息可能不触发回复。可在聊天页点「生成回复草稿」处理这条消息。
- 模块依赖 BOSS 的界面结构。客户端升级后，按钮显示、会话识别、批量删除或自动回复可能受影响。

## 构建

需要 Windows PowerShell、Java 17（包含 `java.exe` 和 `keytool.exe`）、Android SDK Platform 35 和 Build Tools 35.0.0。在仓库根目录运行：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\build.ps1
```

脚本通过 `JAVA_HOME` 和 `ANDROID_HOME` 或 `ANDROID_SDK_ROOT` 查找工具。也可在 PowerShell 中直接指定路径：

```powershell
.\build.ps1 -JavaBin 'C:\Tools\jdk-17\bin' `
  -AndroidJar 'C:\Android\Sdk\platforms\android-35\android.jar' `
  -BuildTools 'C:\Android\Sdk\build-tools\35.0.0'
```

首次构建会从 Maven Central 下载 libxposed API 和 ECJ。默认产物为 `build\outputs\PineBoss.apk`，使用缓存在 `.build\debug.keystore` 的本地调试密钥签名。同一包名的覆盖安装要求签名一致。

## 隐私说明

- 批量删除通过已登录的 BOSS 客户端原生界面完成。PineBoss 的删除流程不向 AI 厂商提交会话内容。
- AI 草稿和自动回复会将当前文字、用于生成回复的近期对话上下文及配置中的坐席提示发送到你指定的模型服务。模拟对话会发送其中输入的测试文本及模拟上下文。模型服务如何保存和处理这些数据，取决于所选服务。
- API Key 使用 Android Keystore 管理的密钥加密后保存在设备上，按配置发送给所选 HTTPS API 作为认证凭据。
- 「全部消息自动回复」需要单独开启，会在满足条件时通过 BOSS 原生发送按钮发出文字。生成前可以先用模拟对话和手动草稿检查效果。
