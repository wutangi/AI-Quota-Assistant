# AI 额度悬浮助手（安卓）v1.3

像手机电池百分比一样的悬浮球，显示 ChatGPT 剩余额度；点开看 5 小时 / 每周两个窗口的剩余百分比和恢复倒计时。

## 安装与使用
1. 安装 `aiquota.apk`（安卓 8.0+，约 41KB）。
2. 打开 App →「登录 ChatGPT」→ 自动打开浏览器，登录 ChatGPT 并确认授权 → 页面提示成功后切回 App（浏览器 PKCE 回环登录，不需要开设备代码开关）。
   - 备用：「设备代码登录」需先在网页版 ChatGPT 设置 → 安全 → 应用安全里开启对应开关（手机 App 安全页没有此开关，2026-12-17 真机确认）；或用「手动同步」。
3. 「开启悬浮球」→ 按提示允许「显示在其他应用上层」→ 回 App 自动开启。
4. 悬浮球可拖动，点开是详情面板（刷新 / 打开App / 收起 / 关闭）。每 5 分钟自动刷新一次额度。

## 口径
- Plus 同时受 5 小时和每周窗口限制，悬浮球百分比 = 两者中更低的剩余（瓶颈）。
- 颜色：绿 >40%，黄 16–40%，红 ≤15%。
- 倒计时每秒走，显示恢复时刻（今天/明天/周X HH:mm）。

## 数据与安全
- 走 Codex 同款浏览器 PKCE 回环登录（设备代码登录为备用）+ 只读用量接口（非公开接口，官方改版可能失效）。
- 令牌用 AndroidKeyStore AES-GCM 加密，只存本机；App 只读额度，不发消息、不消耗额度。
- 刷新失败先确认手机网络能打开 chatgpt.com。

## 工程
- 纯 Java 无第三方依赖，源码 `app/src/com/zhijie/aiquota/`，不用 Gradle。
- 构建：装好 JDK 17 和 Android SDK（build-tools 34.0.0 + platform android-34），设好 `JAVA_HOME` / `ANDROID_HOME` 后 `bash build.sh`，产物 `build/aiquota.apk`；签名 keystore 可用 `KEYSTORE` 等环境变量指定（见脚本头注释）。
- 包名 `com.zhijie.aiquota`，versionCode 4 / versionName 1.3，minSdk 26，targetSdk 34。
- 状态：2026-12-17 真机验证通过——浏览器登录成功，悬浮球在 ChatGPT App 上层显示 67%。

## 免责声明
- 本项目与 OpenAI 无关，非官方产品。用量数据来自非公开接口，OpenAI 改版后可能失效，请自行评估风险。
- 登录走你自己的 ChatGPT 账号授权，令牌只存在你手机本地，不上传任何服务器。

## License
MIT，见 [LICENSE](LICENSE)。
