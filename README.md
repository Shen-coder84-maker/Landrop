# LanDrop 局域网快传

同一 Wi-Fi / 局域网内，电脑与手机之间点对点秒传文件。**不经过任何服务器、不需要登录、不联网也能用**，文件只在两台设备之间直传。

- **Windows 端**：单文件 `LanDrop.exe`，免安装，双击即用，常驻系统托盘，可设开机自启
- **安卓端**：`LanDrop.apk`，安装即用，支持从微信 / QQ / 相册等应用**分享**文件进来直接转发

| Windows | Android |
| --- | --- |
| ![Windows 界面](dist/界面预览.png) | ![Android 界面](dist/安卓界面预览.png) |

## 下载安装

安装程序以 **Release 附件**形式提供（不占仓库体积），点进最新 Release 在 **Assets** 里下载：

👉 **[最新版本下载（Releases）](https://github.com/Shen-coder84-maker/Landrop/releases/latest)**

| 平台 | 附件 | 说明 |
| --- | --- | --- |
| Windows | `LanDrop.exe`（约 16 MB） | 免安装主程序，无需 .NET / Python 环境，双击即用 |
| Android | `LanDrop.apk`（约 71 KB） | 安卓客户端 v1.2（minSdk 21 / Android 5.0+） |

当前版本直达：[v1.2 Release](https://github.com/Shen-coder84-maker/Landrop/releases/tag/v1.2) ·
`LanDrop.exe` → `releases/download/v1.2/LanDrop.exe` · `LanDrop.apk` → `releases/download/v1.2/LanDrop.apk`

> 仓库源码里不含二进制；`dist/` 仅保留界面截图。打完源码后执行 `git tag v1.x && git push origin v1.x`，`.github/workflows/release.yml` 会自动创建 Release 并把 `dist/` 下的 exe、apk 作为附件上传。

## 功能

**Windows**
- 双击即运行，自动打开应用窗口（Edge 无地址栏窗口，观感接近原生）
- 关窗后缩到**系统托盘**常驻，随时可接收文件；右键托盘：打开主界面 / 接收文件夹 / 复制本机地址 / **开机自动启动** / **退出**
- 左栏：自动发现设备 → 点选或拖拽文件（可多选）→ 发送，带实时进度
- 右栏：已接收列表，支持 **打开 / 另存为（系统保存对话框）/ 定位到文件夹 / 删除**
- 设置：改设备名、改接收目录、开机自启开关、一键放行防火墙、复制网页版地址
- 内置网页版：手机浏览器打开 `http://电脑IP:39221/` 也能直接收发

**Android**
- 打开即接收（内嵌 HTTP 服务），广播自动搜索电脑；搜不到可点「手动」输入 `IP:端口`
- 「＋ 添加文件」多选 → 选设备 → 发送，显示百分比与原速进度
- 已接收条目点开：**打开 / 另存为…（系统文件选择器）/ 删除**
- **接收其他应用的分享**：微信 / QQ / 相册 / 文件管理器里「分享 → LanDrop 快传」，文件直接进待发送队列；支持一次分享多个；纯文本分享自动生成 `主题_时间.txt`

## 快速开始

1. 把 `LanDrop.exe` 和 `LanDrop.apk` 分别拷到电脑与手机
2. 电脑双击 exe；首次出现「Windows 已保护你的电脑」点 **更多信息 → 仍要运行**（程序未数字签名），并在防火墙弹窗中允许，或进设置点「放行局域网访问」
3. 手机安装 APK（需允许「安装未知来源应用」），打开并保持首页
4. 手机点「＋ 添加文件」选文件 → 选中电脑 → 发送；电脑则在左栏选设备、拖文件、发送

> 手机与电脑必须在**同一网段**（同一路由器的 Wi-Fi / 同一交换机），且路由器未开启「AP 隔离」。

### 从微信直接分享过来

微信里长按文件/图片 →「分享」→ 选择 **LanDrop 快传**（或用聊天里的「发送到其他应用」），App 自动打开并把文件放进队列，选设备点发送即可，省去"先另存到手机再添加"。

## 常见问题

| 现象 | 处理 |
| --- | --- |
| 搜不到对方设备 | ① 手机点右上「手动」直接输入 `电脑IP:39221`（最快，跳过广播）；② 确认在同一 Wi-Fi/局域网；③ Windows 设置页点「放行局域网访问」；④ 关闭 VPN / 虚拟网卡；⑤ 手机热点模式时电脑需连该热点 |
| 能搜到但发送失败 | 多为防火墙拦截入站，按上一条放行；或对方接收端已退出 |
| 网页版能用、App 搜不到 | 部分路由器屏蔽组播/广播，用「手动」添加即可 |
| 分享后放了很久才发送失败 | 微信给的是临时读权限，重新分享一次即可（会明确提示） |
| 端口被占用 | 39221/39222 被占用时排查冲突程序，日志见 `%APPDATA%\LanDrop\landrop.log` |
| 换了 exe 位置后开机不自启 | 托盘里关掉再打开一次「开机自动启动」重写路径 |

## 协议（两端一致，便于二次开发）

- **传输**：HTTP/1.1，`POST /api/upload?name=<urlencode>`，body 为定长文件流；接收端先写 `.part` 再原子改名，同名自动加 `(1)`
- **发现**：UDP 39222，向 `255.255.255.255`、子网广播与组播 `239.255.42.99` 发送 `LANDROP_SCAN:1`，各端单播回复自身 JSON（含 name / platform / port / id）
- **接口**：`GET /api/info`、`GET /api/state`、`POST /api/scan`、`POST /api/prepare` + `POST /api/put?txid=`（Windows 代理发送，前端轮询 `GET /api/tx?txid=` 取进度）、`GET /api/files`、`POST /api/file/action`
- **配置**：Windows 存 `%APPDATA%\LanDrop\config.json`，接收目录默认 `~/Downloads/LanDrop`

## 目录结构

```
LanDrop/
├─ win/                      Windows 端（Python 3 + 内嵌 Web UI + pystray 托盘）
│  ├─ app.py                 服务端 / 托盘 / 本地文件操作
│  ├─ webui.html             界面（单文件，零外部依赖）
│  ├─ icon.ico / icon.png
│  └─ _smoke_test.py         双实例互通自动化测试
├─ android/                  安卓端（纯框架 Java，无 AndroidX / 无 Gradle）
│  ├─ src/com/landrop/app/   MainActivity / Net / HttpServer / Save
│  ├─ res/ · AndroidManifest.xml
│  ├─ build_apk.sh           aapt2 → javac → d8 → zipalign → apksigner
│  ├─ _jvmtest/              在桌面 JVM 上验证接收服务与发现逻辑
│  └─ _sharetester/          模拟微信分享的测试 App（含 FileProvider）
└─ dist/                     构建产物（exe / apk / 截图）
```

## 构建

**Windows**（需 Python 3.13 + `pyinstaller` `pystray` `pillow`）：

```bash
cd win
python -m PyInstaller --noconfirm --onefile --noconsole --name LanDrop \
  --icon icon.ico --add-data "webui.html;." --add-data "icon.ico;." \
  --hidden-import pystray._win32 app.py
# 产物：win/dist/LanDrop.exe
```

**Android**（需 JDK 17 + Android SDK build-tools 34，路径在脚本顶部改）：

```bash
cd android
bash build_apk.sh
# 产物：dist/LanDrop.apk（首次运行会自动生成签名证书 landrop.jks）
```

> `dist/LanDrop.exe` 与 `dist/LanDrop.apk` 已加入 `.gitignore`，构建产物不进源码树，随 Release 附件分发。

脚本特点：不依赖 Gradle；编译失败会**硬终止**，且出包前用 dexdump 校验 `MainActivity / Net / Save / HttpServer` 四个类必须存在（防止"装上闪退"的坑）。

## 版本记录

**v1.2**
- 新增：支持微信 / QQ / 相册等应用「分享」文件或文本进来，直接进待发送队列（可多个）
- 新增：纯文本分享自动落成 `主题_时间.txt`
- 修复：分享来源无文件大小时先落地缓存副本再发送
- 修复：`file://` 等来源缺显示名时用路径末段作文件名

**v1.1**
- 修复：安装后闪退（构建脚本吞掉 javac 错误导致 `MainActivity` 未进 dex）；出包前增加类完整性校验
- 修复：设备列表把自己列成一台设备
- 新增：安卓端「手动」添加设备；崩溃自动写 `crash.log`

**v1.0** 首个版本

## 说明

- `LanDrop.exe` 未做数字签名，SmartScreen 提示属正常；如需分发请自行签名。
- 仓库中的签名证书 `android/landrop.jks` **未提交**，构建时自动生成；正式上架请替换为自己的证书。
