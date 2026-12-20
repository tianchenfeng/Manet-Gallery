# Manet Gallery

面向 Android 11 及以上的本地智能相册。支持图片与视频混合浏览、人物分组与纠错、多人合照筛选、随机幻灯片和文件夹黑白名单。名单可选用本地 JSON 自动备份。人脸分析在手机上运行。

[下载 ARM64 测试版](https://github.com/tianchenfeng/Manet-Gallery/releases/latest)

此版本为离线调试构建，适合测试。调试包允许已授权的调试工具访问应用数据。名单备份含目录路径，请自行妥善保管。切换到空白名单会排除所有目录。

## 编译

使用 JDK 17、Android SDK 37、项目指定的 NDK 与 CMake、Python 3、Bash 和 cmp。在 Linux 或兼容环境运行

```sh
./gradlew :app:assembleOfflineDebug -Plightforge.abis=arm64-v8a --no-configuration-cache
```

输出位于 `app/build/outputs/apk/offline/debug/`。本地签名不同的 APK 无法直接覆盖已安装的发布包。源码快照省略了上游截图与测试媒体，依赖这些素材的设备测试需从上游补齐。

## 致谢与许可

基于 [LibreStatic/lightforge](https://github.com/LibreStatic/lightforge/tree/89e09cc458620ba4fd199176e8d80bfbc5937b2a) 修改，保留原作者版权声明。主要改动涉及应用入口、界面、数据库、人物分析、目录规则与播放。项目代码沿用 Apache License 2.0，第三方组件和模型遵循各自的许可，详见 LICENSE、COPYRIGHT、app/src/main/assets/licenses 和 docs/models/licenses。
