# Walkie Talkie

本仓库包含 TextSend 的桌面端和 Android 端，支持局域网文本传输、扫码配对和自动重连。

| 目录 | 项目 | 构建入口 |
| --- | --- | --- |
| [desktop](desktop/) | Java 17 桌面端 | 在该目录运行 `mvn package`，安装包说明见 [pack](desktop/pack/README.md) |
| [android](android/) | Android 客户端和服务端 | 在该目录运行 `./gradlew assembleDebug`，Windows 使用 `gradlew.bat assembleDebug` |

## 使用

启动电脑端服务，在手机端扫描电脑显示的二维码。下次打开手机客户端时，应用会尝试连接最近配对的电脑。电脑地址、端口或配对密钥变更后，请重新扫码。

**桌面端收到文本后会粘贴到当前焦点窗口，并在 150 毫秒后发送回车。** 请只与可信设备配对，避免在终端或命令提示符获得焦点时接收文本。请勿分享配对二维码或本机配置文件。

## 源码来源

- 桌面端基于 [rmshadows/TextSend_Desktop](https://github.com/rmshadows/TextSend_Desktop/tree/821421ba7d98b877fcccc62241fa95a65079702f)。
- Android 端基于 [rmshadows/TextSend_Android](https://github.com/rmshadows/TextSend_Android/tree/d090bdee2bc003d908989cf932bd35a859b203f1)。

两端保留原项目的 [GNU GPL v3 许可证](LICENSE)。桌面端的 Linux 打包资源中存在仅大小写不同的两个 `.desktop` 文件。在不区分大小写的文件系统上，Git 检出时会提示文件名冲突。
