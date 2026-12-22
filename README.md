# 淦！小米安全访问

这是一个面向小米和 Redmi HyperOS 的 LSPosed 模块。它把部分照片、视频和文件选择请求交给 Android 原生文件选择器（DocumentsUI）。模块使用 libxposed API 102。

## 软件介绍

- **照片和视频**　HyperOS 照片选择器收到普通选图、选视频或取文件请求时，模块尝试打开 DocumentsUI。允许多选的请求会启用原生多选。DocumentsUI 无法沿用照片选择器指定的具体张数上限，返回的是文档 URI，因此依赖照片选择器专用 URI 的应用可能不兼容。「仅允许访问所选照片和视频」由系统完成授权。
- **文件和文件夹**　小米文件管理收到标准的打开文件、取文件、创建文档或选择文件夹请求时，模块尝试转给 DocumentsUI。HyperOS 专用的打开文档请求会转换为标准动作。应用自带的选择界面、系统特殊应用权限和目录访问限制仍由各自的应用或系统处理。
- **模块设置与日志**　模块默认没有桌面图标。从 LSPosed 的「模块设置」可查看 GitHub 仓库地址和开发者，也可打开系统特殊应用权限页面。运行日志支持查看详情、刷新、清空和导出 TXT。本机保留最近 300 条，记录发起应用、来源、时间、操作类型和转发诊断，不记录文件名、路径或 URI。Android 只提供包名时显示包名，未提供调用方身份时显示「未知应用」。

模块依赖 HyperOS 选择器和 DocumentsUI 的系统组件。不同机型或系统版本可能使用不同组件。找不到可用的 DocumentsUI 时，请求会继续走原选择流程。若 DocumentsUI 已匹配但启动失败，模块会结束这次选择，并在日志中记录失败原因。

## 安装与启用

1. 从 [GitHub Releases](https://github.com/wangyupwp/hyperospicker/releases) 下载 APK，或自行编译。安装后，在支持 API 102 的 LSPosed 管理器中启用模块。
2. 按需勾选作用域。`com.android.photopicker` 对应照片和视频，`com.android.fileexplorer` 对应小米文件管理。
3. 重启手机或对应应用进程，再从其他应用发起选择请求。

同时安装过其他接管选择器的模块时，请先停用旧模块中重叠的作用域，避免同一次选择请求弹出两个界面。

## 编译方式

项目附带 Windows PowerShell 构建脚本。准备 JDK 17、Android SDK Platform 36 和 Build Tools 36.0.0。首次编译需要能访问 Maven Central，以下载编译用的 libxposed API。

在 PowerShell 里执行。请把示例路径换成自己的安装路径。

```powershell
git clone https://github.com/wangyupwp/hyperospicker.git
Set-Location hyperospicker

$env:JAVA_HOME = 'C:\Program Files\Java\jdk-17'
$env:ANDROID_HOME = 'C:\Android\Sdk'
powershell -NoProfile -ExecutionPolicy Bypass -File .\build.ps1
```

构建脚本仅启用 V3 签名，验证通过后按版本号保存 APK。下表以 1.7.3 为例。

| 路径 | 用途 |
| --- | --- |
| `build/apk/release/HyperOSPicker-1.7.3.apk` | 使用指定密钥库签名的安装包 |
| `build/apk/debug/HyperOSPicker-1.7.3-debug.apk` | 使用本地调试密钥签名的安装包 |
| `build/HyperOSPicker.apk` | 最近一次成功构建的副本，供已有脚本使用 |
| `build/deps/` | 编译依赖缓存 |
| `build/keys/local-debug.jks` | 新项目自动生成的调试密钥。已有项目也可沿用 `build/local-debug.jks` |

发布时可用自己的密钥库签名。请替换示例中的路径和别名，并在本地终端按提示输入密码。

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\build.ps1 -KeyStore 'C:\keys\release.jks' -KeyAlias 'release'
```

同一包名的后续版本要使用相同的签名密钥才能覆盖安装。请将密钥库和密码保存在仓库之外。

## 许可证

本项目采用 [MIT + NO CLAUDE License（MITNC-1.0）](LICENSE)。该许可证允许符合条件的使用者修改、分发和商用，并对 Anthropic 及相关主体设有限制。再分发时请保留版权声明、许可声明和第 2 节条款。详见 [MITNC 上游说明](https://github.com/the-shop/mitnc)。
