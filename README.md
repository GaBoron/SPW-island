<p align="center">
  <img src="docs/assets/README-hero.png" width="320" alt="灵动词岛预览">
</p>

<h1 align="center">灵动词岛 for SPW</h1>

<p align="center">让 Salt Player 的歌词成为桌面的一部分。<br>逐字高亮、流畅动效、液态玻璃与便捷的播放控制。</p>

<p align="center"><a href="https://steamcommunity.com/sharedfiles/filedetails/?id=3821553308"><img src="docs/badges/workshop.svg" alt="创意工坊"></a> <a href="https://github.com/GaBoron/SPW-island/releases/tag/v3.2.0"><img src="docs/badges/release.svg" alt="v3.2.0"></a> <a href="docs/installation.md"><img src="docs/badges/spw-119.svg" alt="SPW 1.19.0+"></a> <a href="docs/compatibility.md"><img src="docs/badges/windows-10-11.svg" alt="Windows 10 / 11"></a> <a href="docs/README.md"><img src="docs/badges/docs.svg" alt="文档中心"></a> <a href="docs/obs.md"><img src="docs/badges/obs.svg" alt="OBS 兼容"></a> <a href="https://github.com/GaBoron/SPW-island/issues"><img src="docs/badges/issues.svg" alt="问题反馈"></a> <a href="https://afdian.com/a/gaboron"><img src="docs/badges/sponsor.svg" alt="赞助支持"></a> <a href="THIRD_PARTY_NOTICES.md"><img src="docs/badges/gpl-agpl.svg" alt="GPL-3.0 + AGPL-3.0"></a></p>

灵动词岛是 Salt Player for Windows（SPW）的桌面歌词插件。在不离开当前应用的情况下查看歌词、封面与频谱，悬停展开播放控制、进度、音量和队列。

## 功能

| 功能 | 说明 |
| :--- | :--- |
| 歌词 | 逐字高亮、长音强调、翻译、多行歌词与 AMLL 风格动效 |
| 外观 | 胶囊或顶部刘海，可调整字体、圆角、宽度和配色 |
| 背景 | 深浅单色、多彩、流光、高斯模糊及液态玻璃 |
| 播放控制 | 切歌、暂停、进度、播放模式、音量和队列 |
| 桌面交互 | 九宫格吸附、穿透、自动隐藏、快捷键与低性能模式 |
| OBS | 透明来源或场景滤镜，支持独立位置、缩放和输出帧率 |

## 开始使用

1. 从 [Steam 创意工坊](https://steamcommunity.com/sharedfiles/filedetails/?id=3821553308) 订阅，或从 [GitHub Releases](https://github.com/GaBoron/SPW-island/releases/latest) 下载 `spw-island-<版本>.spmod`，在 SPW 插件管理中导入。
2. 启用灵动词岛，播放一首有歌词的歌曲。悬停词岛即可展开播放控制。
3. 在 SPW 插件设置中调整外观、歌词与桌面行为。

需要 Windows 10 / 11 x64、可用的 Direct3D 图形环境和支持 Workshop API dev23 的 SPW（1.19.0+）。高斯模糊、液态玻璃与实时频谱有额外要求，详见[兼容性与限制](docs/compatibility.md)。

词岛不包含遥测功能，也不负责联网搜词；搭配 [SPW Lyrics](https://github.com/GaBoron/SPW-Lyrics) 可直接读取其进程内歌词接口，获得完整歌词、逐字时间和有效偏移。未安装时仍可使用 SPW 提供的歌词。

## 文档

| 主题 | 文档 |
| :--- | :--- |
| 使用 | [安装与更新](docs/installation.md) · [使用与设置](docs/usage.md) · [OBS 配置](docs/obs.md) |
| 支持 | [兼容性与限制](docs/compatibility.md) · [故障排查](docs/troubleshooting.md) · [隐私条款](docs/privacy.md) |
| 开发 | [开发指南](docs/development.md) · [贡献指南](CONTRIBUTING.md) · [回归检查](test/README.md) |

QQ 交流群：`1054809039`。问题反馈和功能建议请提交 [Issue](https://github.com/GaBoron/SPW-island/issues)。

## 许可与致谢

灵动词岛的原创视觉概念来自 [Lyricify / WXRIW（XY Wang）](https://github.com/WXRIW/Lyricify-App#lyricify-原创)，本项目依据 CC BY-SA 4.0 独立实现，并非 Lyricify 官方产品。

项目自有程序采用 GPL-3.0-only，AMLL 歌词动画和流光背景移植采用 AGPL-3.0-only。视觉、交互改编及文档采用 CC BY-SA 4.0。完整署名、来源及随包许可见 [第三方许可与署名](THIRD_PARTY_NOTICES.md) 和 [LICENSE](LICENSE)。
