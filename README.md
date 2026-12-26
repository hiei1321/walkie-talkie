# Walkie Talkie

## 说明

实现使用一个手机分别向不同电脑端发送文本内容，电脑端收到后填写当前焦点所在的文本框，并自动回车。我个人用于使用手机控制多台电脑的codex交互。操作方法：1）在手机上利用输入法语音输入识别功能把语音转成文字。2）转文字后可自行修改 3） 发送到某台电脑的codex上自动提交。 一个廉价的省token的与AI协作方式。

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
