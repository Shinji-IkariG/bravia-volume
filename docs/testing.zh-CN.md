# 电视验证与发布清单

[中文说明](../README.zh-CN.md) · [English](testing.md)

## 已验证范围

v1.1 在索尼 XR-75X90K、港版 6.7612、Android TV 10 和漫步者 S2000MKII 上进行了本地测试。实际切换了音箱的光纤和蓝牙输入，使用 Android 按键事件模拟遥控器操作。以下检查确认了电视端行为，实际听感和刚连上时的响度变化仍需试听。

| 检查项 | 本地观察结果 |
| --- | --- |
| 两项全部停用 | 前台服务退出。 |
| 未授权 PCM | 蓝牙可提交修复请求，光纤显示授权步骤。 |
| 校准和连续按键 | 停止调节后原生音量与厂商底层回读一致。长按过程需按下文单独验证。 |
| 主动调到 0 | 从 1 按到 0 及手动校准到 0，均可记住 0。该机型直接设置为 0 还会触发静音。 |
| 临时静音和待机 | 暂时出现的 0 未覆盖记忆，解除静音或唤醒后会重新写入。 |
| 蓝牙重连 | 电视再次报告支持绝对音量，应用重新提交关闭请求。调整蓝牙音量不改变光纤记忆。 |
| 返回光纤 | 原生「音响系统」和 PCM 均恢复原值。 |
| 自动启动开关 | 开启时覆盖安装可恢复运行。关闭时覆盖安装后服务保持停止，手动打开应用后恢复。 |
| 接口识别 | 国行 6.6464 和港版 6.7612 的系统框架离线样本均通过蓝牙接口检查。合并版只在港版系统做过实机测试。 |

其他型号、系统版本、音箱需要独立验证。短时间待机测试不能证明休眠数天后的表现。

## 实现

- [VolumeService](../app/src/main/java/org/braviavolume/VolumeService.java) 管理一个前台服务和一条通知。未导出的接收器处理解锁前启动、正常开机和覆盖安装，开机不会打开界面。
- [BluetoothController](../app/src/main/java/org/braviavolume/BluetoothController.java) 监听 A2DP、音频设备、蓝牙适配器和屏幕事件，通过全局单向请求让电视本地调节音量。连接初期短暂重试，成功后等待下一个事件。按键和长按速度全部由 Android 控制。应用运行时核对系统框架的方法签名和调用编号，无法验证时停止调用。不会存储音箱地址或修改蓝牙持久属性。
- [AudioRoute](../app/src/main/java/org/braviavolume/AudioRoute.java) 检查当前媒体输出设备和索尼的 `audio.speakers` 偏好。实测机型的光纤输出共用扬声器音量索引，如果无法读到索尼设置且输出有歧义，应用会暂停。应用无法独立判断线缆连接或音频格式。
- [PcmController](../app/src/main/java/org/braviavolume/PcmController.java) 串行处理校准、恢复和按键变化。[PcmWriter](../app/src/main/java/org/braviavolume/PcmWriter.java) 允许一次写入进行，同时只保留最新的待写目标。长按时在实际写入前读取原生音量，即使检查输出期间已发生下一次调节也能持续工作。静音、切换输出或校准会让之前的操作失效，厂商服务仍可能完成已经开始的调用。[PcmBackend](../app/src/main/java/org/braviavolume/PcmBackend.java) 验证系统应用、签名、权限和服务描述符，通过电视自带的接口代理写入 `g_audio__digital_audio_out_volume`。
- 各功能开关、界面语言和上次成功的 PCM 值保存在应用本地，可在开机解锁前访问。应用禁止系统备份，不录音、不上传数据。唯一导出的应用组件是电视启动界面。

## 长按回归检查

电视负责按键重复和绘制音量条。光纤输出时，即使数字在变化，PCM 音量也可能停住。1.1.0 在上一次输出检查完成前收到新按键时，可能连续放弃写入。只对比松手后的数值无法发现这个问题。

- 暂停播放，分别长按真实遥控器的加减键至少两秒，独立记录原生媒体音量、数字输出读回值和松手时间。实测机型可对照 `setVolumeIndex stream 3` 和 `g_audio__digital_audio_out_volume` 的 `getConfigValue_native` 日志，其他机型可能没有这些记录。
- 按住期间应有多次方向正确的中间值，松手后核对终值并检查有无继续调节。单次 Android `input keyevent --longpress` 无法模拟持续数秒的重复事件。
- [PcmWriterTest](../app/src/test/java/org/braviavolume/PcmWriterTest.java) 使用虚拟时钟模拟每 48 和 66 毫秒一次调节、滞后的广播和每轮耗时 200 毫秒的检查与写入。测试检查实际调用、最长间隔、取消、快速反向和终值。
- 蓝牙模式下，原生音量应自行变化，光纤音量应保持。核对重连后只有短暂的重复请求，稳定后不再周期重写。

## 验证修改

1. 使用 JDK 17 和 SDK 34，执行[中文说明](../README.zh-CN.md#开发)里的开发命令。调试包位于 `app/build/outputs/apk/debug/app-debug.apk`。如已安装正式版和两个旧版应用，请先在系统设置中停用，避免多个服务同时控制音量。
2. 先检查未授权时蓝牙能否启动，以及光纤的授权提示。按需授权，调试包使用下方命令。
3. 暂停播放、调低音箱自身音量，记录初始数值。测试校准、取消、连续按键、主动调到 0、静音和解除静音。通过索尼「数字音频输出音量」菜单或底层回读交叉验证。单看应用状态不足以确认实际输出。检查播放器内只有原生音量条。
4. 将音箱切到蓝牙，等待电视连接。调节蓝牙音量后切回光纤，确认两路记忆独立。切换其他输出查看暂停状态。检查待机时的静音和唤醒过程中的按键。
5. 单独验证各个开关。两项全关时前台服务应退出。分别在自启开启和关闭时测试覆盖安装和整机重启，确认按设定恢复且不弹出主界面。
6. 用较低音量试听短按、持续按键和刚重连时的声音。测试结束后恢复原始输出与音量。

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant org.braviavolume.debug android.permission.WRITE_SECURE_SETTINGS
adb shell dumpsys activity service org.braviavolume.debug/org.braviavolume.VolumeService
```

正式版移除了详细诊断输出。可通过应用状态页、Android 服务列表和电视菜单检查。现场日志、其他应用截图和设备标识须保存在仓库之外。

## 发布

提交与标签使用 GitHub 公开用户名及对应的 noreply 邮箱。请在本机启用 Git 钩子。公开文件和固定二进制资源由 `tools/check_public_tree.py` 逐项列出。添加文件时同步更新检查和测试。在包含完整历史的检出中暂存目标文件后再执行隐私检查。

1. 调整根构建文件中的 `releaseName` 与 `releaseCode`，提交后从干净目录构建，核对 APK 内记录的提交号和准备打标签的提交一致。
2. 在可信的本机签名环境中提供 `BRAVIA_KEYSTORE`、`BRAVIA_ALIAS`、`BRAVIA_STORE_PASS` 和 `BRAVIA_KEY_PASS`。密钥和发行包存放在仓库之外。CI 无需签名凭据。
3. 运行下列命令，核对签名证书与上一个合并版一致。两个旧版各有独立签名。
4. 在测试电视上安装准备发布的同一份 APK 并复测。发行页仅上传 `bravia-volume.apk` 和 `SHA256SUMS`，重新下载并核对文件及标签对应的自动化检查结果。

```sh
./gradlew clean test lintRelease assembleDebug assembleRelease
python3 tools/check_apks.py
python3 tools/sign_release.py --output ../signed-release
python3 tools/check_apks.py --signed-dir ../signed-release
```

侧载版保留目标 API 28，以维持已验证的音频行为。Lint 会提示使用了内部音频接口。固定版本的 R8 库仅用于生成测试样本。升级 SDK 本身不能保证厂商音频接口依然可用。
