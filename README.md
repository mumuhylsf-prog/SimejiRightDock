# Simeji 大屏右靠适配（LSPosed 模块）

让 **Simeji 输入法** 在折叠屏展开 / 平板大屏状态下，始终自动贴靠屏幕**右半侧**（默认 50% 宽度）而不是全屏撑满；同时保持**左半侧空白区域完全透明且触摸穿透**，折叠回外屏时自动恢复全宽。

## 核心实现原理

1. **禁止大屏全屏编辑模式**：Hook `InputMethodService.onEvaluateFullscreenMode()` 返回 `false`。
2. **容器缩宽 + 右下对齐**：Hook `InputMethodService` 的 `setInputView` / `setCandidatesView` / `onStartInputView` / `onConfigurationChanged` / `updateInputViewShown`，将 `mInputArea`（或 `mInputFrame`/`mCandidatesFrame`）宽度锁定为 `realScreenWidth * widthRatio` 并设置 `Gravity.RIGHT | Gravity.BOTTOM`，背景置透明；同时挂载 `OnLayoutChangeListener` 防止切换键盘面板时被重置。
3. **左半侧触摸穿透**：Hook `InputMethodService.onComputeInsets(Insets)`，使用 `TOUCHABLE_INSETS_REGION` 将输入法可触摸区域精确限制在右侧键盘矩形内，左半侧点击直接透传给底层应用。
4. **按键宽度重算兼容**：针对按 `DisplayMetrics.widthPixels` 计算按键宽度的 Simeji 版本，提供「伪装输入法屏幕宽度」开关（默认开启，且返回副本并避开 Simeji 自身设置页面，不会破坏外屏或设置页排版）。
5. **免重启实时配置**：基于 LSPosed 新版 `XSharedPreferences`（`xposedminversion=93`，`xposedsharedprefs=true`），修改宽度、边距、触发阈值后重新唤起键盘即刻生效。

## 编译 APK 的两种方式

### 方式一：Android Studio / 本地 Gradle
1. 用 Android Studio 打开本项目目录（需 JDK 17 与 Android SDK 35）。
2. 执行 **Build → Build APK(s)**，或命令行运行：
   ```bash
   gradle assembleDebug
   ```
3. 生成的 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`（已带 debug 签名，可直接安装）。

### 方式二：GitHub Actions 云端自动编译（无需本地装 Android Studio）
1. 将本目录推送到任意 GitHub 仓库。
2. 在仓库 **Actions** 页面运行 `Build LSPosed Module APK`，下载产物 `SimejiRightDock-debug-apk` 中的 `app-debug.apk` 安装即可。

## 安装与激活步骤

1. 安装编译好的 `app-debug.apk`。
2. 打开 **LSPosed 管理器** → 模块 → 启用 **「Simeji 大屏右靠适配」**。
3. 在作用域中勾选 **Simeji**（默认推荐作用域为 `com.adamrocker.android.input.simeji`；如果你使用的是改包名/多开版，直接勾选对应包名即可）。
4. 强行停止一次 Simeji（或重启手机）使模块注入生效。
5. 打开桌面上的 **「Simeji 大屏右靠适配」** 图标，可在页面底部实时测试框里直接调出 Simeji 调试宽度、边距、触发模式。

## 常见问题排查

- **键盘右半截被裁切 / 按键超出屏幕**：确认设置页中的「伪装输入法屏幕宽度」处于**开启**状态，然后强行停止 Simeji 再试。
- **键盘整体缩放异常或过于拥挤**：尝试关闭「伪装输入法屏幕宽度」，或适当把「键盘宽度占比」调到 `52%~55%`。
- **展开态没有触发**：查看设置页顶部的「当前屏幕」参数（`宽 xxx dp，最小宽 xxx dp`），确认是否达到「大屏判定阈值」（默认 `600 dp`），必要时下调阈值或切换为「当前宽度 w >= 阈值」。
- **机型差异排查**：打开「输出调试日志到 LSPosed」，复现一次唤起键盘后导出 LSPosed 日志中带 `[SimejiRightDock]` 的行即可定位。
