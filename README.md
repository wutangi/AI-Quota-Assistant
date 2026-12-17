<div align="center">
  <img src="logo.png" width="76" alt="AI额度悬浮助手图标">
  <h1>AI额度悬浮助手</h1>
  <p>像手机电池百分比一样，把 ChatGPT 剩余额度浮在屏幕上。点开就能看恢复倒计时。</p>
  <p><b>安卓 8.0+ · 41KB · 简体中文</b></p>
  <img src="docs/screenshot.jpg" width="320" alt="真机实拍：悬浮球浮在 ChatGPT App 上层，右上角显示 67%">
  <p><sub>真机实拍 · 右上角 67% 就是当前剩余额度</sub></p>
</div>

## 快速开始

这是一个安卓悬浮球 App，显示 ChatGPT 的剩余额度。悬浮球百分比 = 5 小时窗口和每周窗口中更低的剩余（瓶颈），因为两个窗口都要有余量才能用。

1. 在 [Releases](https://github.com/wutangi/AI-Quota-Assistant/releases) 下载 `aiquota.apk` 并安装（安卓 8.0+，约 41KB）。
2. 打开 App，点 **登录 ChatGPT**，自动打开浏览器登录并确认授权，页面提示成功后切回 App。不用把密码给 App，也不用开设备代码开关。
3. 点 **开启悬浮球**，按提示允许「显示在其他应用上层」，回 App 自动开启。
4. 悬浮球可拖动；点开是详情面板，能看两个窗口的剩余百分比、恢复倒计时和恢复时刻。颜色：绿 >40%，黄 16–40%，红 ≤15%。每 5 分钟自动刷新一次，点开面板也会刷新。

> **保护你的账号信息**
> 登录令牌用 AndroidKeyStore AES-GCM 加密，只存在你手机本地，不上传任何服务器。App 只读额度，不发消息、不消耗额度。

## 额度怎么算

- **即时（Instant）模式纯文字聊天不扣额度**，联网搜索、问上传文件也不扣；聊再多悬浮球百分比也不会掉。
- 更高推理、进阶模型、语音、生图、深度研究会扣额度，扣的就是悬浮球显示的这一份（ChatGPT 与 Codex 共用）。
- Plus 同时受 5 小时和每周窗口限制：5 小时窗口恢复了，每周额度没恢复照样用不了高推理，所以悬浮球取两者更低的那个。
- 不想被自动升档扣额度：ChatGPT 设置 → 通用，关掉 Higher Intelligence，它就只会建议、不会自动切。

## 备用方式

- **设备代码登录**：需要先在网页版 ChatGPT 设置 → 安全 → 应用安全里开启对应开关（手机 App 安全页没有此开关，2026-12-17 真机确认）。
- **手动同步**：登录不了时，在 App 里手动填 ChatGPT 设置 → 用量页看到的剩余百分比和恢复时间，悬浮球照样能用。
- 刷新失败时，先确认手机网络能打开 chatgpt.com。

## 自己构建

纯 Java、无第三方依赖、不用 Gradle。装好 JDK 17 和 Android SDK（build-tools 34.0.0 + platform android-34），设好 `JAVA_HOME` / `ANDROID_HOME` 后：

```bash
bash build.sh
```

产物是 `build/aiquota.apk`；签名 keystore 可用 `KEYSTORE` 等环境变量指定（见脚本头注释）。包名 `com.zhijie.aiquota`，minSdk 26，targetSdk 34。

## 许可

本项目采用 [MIT](LICENSE) 许可。本项目为独立开发的第三方工具，与 OpenAI 无隶属关系。额度数据来自非公开接口，OpenAI 改版后可能失效，请自行评估风险；失效了欢迎提 Issue。
