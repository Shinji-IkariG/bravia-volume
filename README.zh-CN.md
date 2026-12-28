# BRAVIA 音量

[English](README.md) · 简体中文 · [非商业许可](LICENSE)

用索尼电视遥控器调节蓝牙音箱和光纤 PCM 输出。一个应用保留原生音量条、长按速度和两路各自的音量记忆。两项功能按需开启。

**[下载 APK](https://github.com/Shinji-IkariG/bravia-volume/releases/latest/download/bravia-volume.apk)** · [发行版和校验值](https://github.com/Shinji-IkariG/bravia-volume/releases/latest) · [测试与开发](docs/testing.zh-CN.md)

![电视端的 BRAVIA 音量主界面，蓝牙和光纤 PCM 分别控制](docs/dashboard.zh-CN.png)

| 遇到的情况 | 启用功能 | 工作方式 |
| --- | --- | --- |
| 蓝牙音量条在动，音箱依然很响 | **蓝牙音量修复** | 开机及重新连接时请求由电视本地调节输出，对电视上的所有蓝牙音频设备生效。 |
| 光纤声音大小固定 | **光纤 PCM 同步** | 将原生 0–100 音量写入索尼的数字音频输出。记住上次成功写入值，唤醒或从蓝牙切回后恢复。 |

应用在电视上独立运行，无需 root、无障碍服务、悬浮窗、联网权限或电脑常驻。音箱自身遥控器仍独立调节音量。

## 安装

**先调低音箱自身音量。** 切换输入、重新连接和校准都可能立即改变响度。请使用可信电脑，通过 ADB 连接并获得电视授权。从同一次发行中下载 `bravia-volume.apk` 和 `SHA256SUMS`。

```sh
shasum -a 256 -c SHA256SUMS
adb install -r bravia-volume.apk
```

**从 v1.0 的两个独立应用迁移时**，先记下光纤音量，再从电视应用设置里停用或卸载旧应用。合并版使用新的包名 `org.braviavolume` 和独立签名，会检测可能冲突的旧应用。停用旧应用可保留其配置以便回退。新应用需重新授权和校准。

### 蓝牙

打开 **BRAVIA 音量**，开启 **蓝牙音量修复**，连接音箱并从较低音量开始试听。此功能无需额外 ADB 授权。如需恢复电视的默认处理方式，请停用修复并重新连接蓝牙。

蓝牙设备连接时可能重新协商绝对音量。应用在音频设备接入时再次提交关闭请求，并在连接初期分次复查。仍可能出现短暂响度变化，系统接受请求后还需听音确认。

### 光纤 PCM

1. 电视音频设置中选择 **音响系统**，将 **数字音频输出** 设为 **PCM**，记下 **数字音频输出音量**。暂停播放，保持电视未静音。
2. 执行下方的一次性授权命令。该开发权限范围较大，应用仅用它连接索尼设置服务，代码将写入目标限定为数字音频输出音量。
3. 打开 **光纤 PCM 同步**。首次使用时，用左右键将起始音量调到刚才记下的值，选择 **应用并开启同步**，立即对齐原生音量条和 PCM 音量。
4. 按返回键退出应用，播放内容测试短按与长按。如在索尼菜单中单独调整过数字输出音量，请重新进入 **PCM 校准**。

```sh
adb shell pm grant org.braviavolume android.permission.WRITE_SECURE_SETTINGS
```

应用会核对媒体输出和索尼的扬声器设置，遇到蓝牙、耳机、其他输出、待机或静音时暂停同步。电视无法判断外部音箱实际选中的输入。主界面显示系统音量和 **上次成功写入的 PCM 值**，无法直接测量音箱响度或确认数字输出格式。

首次安装时两项音量功能均关闭。**开机自动启动** 默认打开，只恢复已开启的功能。关闭自启后，重启或更新应用时需主动打开一次应用。两项功能全部关闭后，后台服务自动停止。通过 **状态与设置说明 → 显示语言** 可选择应用语言。

如需撤销 PCM 授权，先关闭同步。卸载应用也会移除开发授权和本地偏好，电视保留最后的数字音频输出音量。

```sh
adb shell pm revoke org.braviavolume android.permission.WRITE_SECURE_SETTINGS
```

## 兼容性

- 面向搭载 Android 9 及以上系统的索尼 BRAVIA 电视，采用侧载安装。实测设备为 XR-75X90K、Android TV 10、港版 6.7612 和漫步者 S2000MKII。详见[验证范围与限制](docs/testing.zh-CN.md)。
- 蓝牙功能会检查电视自带的音频接口。光纤要求媒体音量范围为 0–100、当前输出受支持，并存在系统同签名的 Sony ProSettings 服务。应用不限制具体固件编号和地区，系统升级仍可能改变或限制非公开接口。
- ARC/eARC、压缩音频和直通未纳入验证。应用不会转换音频或更改数字输出格式。

## 开发

使用 JDK 17、Android SDK Platform 34、Build Tools 34.0.0，设置 `ANDROID_HOME`，通过项目内的 Gradle Wrapper 构建。工程只有一个 `app` 模块，无第三方运行时依赖，包含英文、简体中文和繁体中文界面。

```sh
git config --local core.hooksPath .githooks
python3 tools/check_public_tree.py --identity --staged
python3 tools/test_public_tree.py
./gradlew test lintRelease assembleDebug assembleRelease
python3 tools/check_apks.py
```

本地诊断、隐私要求和签名流程见[开发与发布清单](docs/testing.zh-CN.md)。

## 许可证

项目采用 [PolyForm Noncommercial 1.0.0](LICENSE)，允许按条款进行非商业使用、修改和再分发。商业使用需要另行获得授权。[Gradle Wrapper](gradle/LICENSE) 保留其独立许可。

本项目由社区独立维护。BRAVIA 为索尼商标。
