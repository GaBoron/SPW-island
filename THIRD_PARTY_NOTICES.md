# 第三方许可与署名

Copyright © 2026 GaBoron

本文件列明完整 `.spmod` 的第三方来源、署名与许可。GNOME 和 KWin 配套包也附有本文件，以及其源码适用的 GPL-3.0 和 Backdrop 原始许可。下列其他许可文件和源码归档位于完整插件包中。

## 改编来源

### 灵动词岛（Lyricify）

“灵动词岛 / Dynamic Lyrics Island”由 **Lyricify / WXRIW（XY Wang）** 于 2022-09-30 首次创作，并于 Lyricify 3.8.1-release 公开。原作及本项目的视觉、交互改编采用 [CC BY-SA 4.0](licenses/CC-BY-SA-4.0.txt)。[原创与许可声明](https://github.com/WXRIW/Lyricify-App#lyricify-原创)

本项目独立实现了面向 SPW 的播放接入、歌词绘制、动画、窗口与屏幕位置控制。项目自有程序代码采用 [GPL-3.0-only](LICENSE)，文档采用 [CC BY-SA 4.0](licenses/CC-BY-SA-4.0.txt)。Creative Commons 将 GPLv3 列为 CC BY-SA 4.0 的单向兼容许可，原作仍适用 CC BY-SA 4.0。插件未包含 Lyricify 程序、标志、截图或非公开源码，也未获 Lyricify 或 WXRIW 认可或赞助。[CC BY-SA 4.0 兼容许可列表](https://creativecommons.org/compatible-licenses/)

### AMLL 歌词动画

Copyright 归 Apple Music-like Lyrics 各贡献者所有，包括 Steve-xmh。GaBoron 于 2026-09-04 从提交 `58ccd3ffae7ec4e9a6d1cdb0dd88ac8c767f68a8` 的 `packages/core/src/lyric-player/dom/lyric-line.ts` 将逐字抬升、长音强调曲线、持续时间缩放与末词增强移植到 Kotlin `AmllMotion.kt`，并适配 SPW 的单行歌词绘制。插件未内嵌 AMLL 的 DOM、WebGL 或弹簧库。[AMLL 原始实现](https://github.com/amll-dev/applemusic-like-lyrics/blob/58ccd3ffae7ec4e9a6d1cdb0dd88ac8c767f68a8/packages/core/src/lyric-player/dom/lyric-line.ts)

`AmllMotion.kt` 采用 [AGPL-3.0-only](licenses/AGPL-3.0.txt)。插件依据 GPLv3 和 AGPLv3 第 13 条组合分发，并附两份许可和对应源码。

### AndroidLiquidGlass / Backdrop

Copyright 2025 Kyant。改编自提交 `65ab177e90e5c1d8c62e70cf7755841982da65f6` 的 Backdrop，源许可为 [Apache-2.0（Backdrop 原文）](licenses/AndroidLiquidGlass-LICENSE.txt)。原始实现位于 `backdrop/src/commonMain/kotlin/com/kyant/backdrop/` 下的 `internal/Shaders.kt`、`effects/ColorFilter.kt`、`highlight/HighlightModifier.kt` 与 `highlight/HighlightStyle.kt`，并参考了 `catalog/components/LiquidButton.kt`。[Backdrop 源码](https://github.com/Kyant0/AndroidLiquidGlass/tree/65ab177e90e5c1d8c62e70cf7755841982da65f6)

- 2026-10-15 将折射、七采样色散与高光算法移植到 Windows 的 `IslandGlassShaders.kt`、`IslandGlassImage.kt` 和 `IslandGlassHighlight.kt`。改用桌面裁片与词岛动态轮廓，调整了滤镜合成、光照与色散范围。Backdrop 的 Compose 组件未随改编引入。
- 2026-10-29 将折射、色散与方向光照适配到 GNOME 的 Cogl 着色器 `gnome-glass/glass.glsl`。
- 2026-10-31 将同一光学实现适配到 KWin 着色器 `native/kwin-glass/shaders/glass.frag`。

### KWin 合成器接入

2026-10-31 将上游的帧缓冲分配、重绘、GPU 拷贝及窗口透明度处理改编到 `native/kwin-glass/`，用于绑定特定 SPW 进程及窗口的配套模块。原始实现采用 GPL-2.0-or-later，改编模块及其完整源码以 [GPL-3.0-only](LICENSE) 分发。

- KDE KWin 的 `src/plugins/blur/blur.cpp` 和 `src/effect/offscreeneffect.cpp`，Plasma/6.8 提交 `53ac56a5caf16f090360c80eea6d8b8424b8de52`。Copyright 2010 Fredrik Höglund、2011 Philipp Knechtges、2018 Alex Nemeth、2021 Vlad Zahorodnii 及 KDE 各贡献者。[KDE KWin 源码](https://invent.kde.org/plasma/kwin/-/tree/53ac56a5caf16f090360c80eea6d8b8424b8de52)
- 4v3ngR/kwin-effects-glass 的 `src/blur.cpp`，提交 `1edd1cdb382dacf0c8b9cb4bd28011c8de95eb58`。[kwin-effects-glass 源码](https://github.com/4v3ngR/kwin-effects-glass/blob/1edd1cdb382dacf0c8b9cb4bd28011c8de95eb58/src/blur.cpp)

### SPW Lyrics 宿主状态识别

Copyright © 2026 GaBoron。`HostPlayerTarget.java` 改编了 SPW Lyrics 的界面结构识别逻辑，用于观察宿主播放页与焦点状态。源许可为 [MIT](licenses/SPW-Lyrics-MIT.txt)。[SPW Lyrics](https://github.com/GaBoron/SPW-Lyrics)

### SPW Workshop 构建示例与 Gradle Wrapper

构建布局改编自 Workshop API 的 `0.1.0-dev20` 示例，Copyright © 2025 SPW Workshop API Team。示例适用其单独的[上游许可原文](licenses/SPW-Workshop-Example-LICENSE.txt)。[Workshop 构建示例](https://github.com/Moriafly/spw-workshop-api/tree/0.1.0-dev20/example)

源码附带该仓库同一版本的 Gradle Wrapper，版权归 Gradle 贡献者所有，采用 [Apache-2.0](licenses/Apache-2.0.txt)。项目将 Wrapper 配置改为下载 Gradle 9.8.0 并校验发行包的 SHA-256。

## 随插件分发的依赖和字体

| 项目 | 用途 | 许可证与随附材料 |
| --- | --- | --- |
| [Gson](https://github.com/google/gson/tree/gson-parent-2.11.0) 与 [Error Prone Annotations](https://github.com/google/error-prone) | JSON 与传递依赖的注解 | [Apache-2.0](licenses/Apache-2.0.txt) |
| [Jaudiotagger](https://www.jthink.net/jaudiotagger/)，Copyright Paul Taylor 及贡献者 | 读取本地音频元数据 | [LGPL-2.1-or-later](licenses/LGPL-2.1.txt)。未修改的 `lib/jaudiotagger-3.0.1.jar` 可独立替换，对应源码见 `source/jaudiotagger-3.0.1-sources.jar` |
| [Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform) 与 [AndroidX](https://github.com/androidx/androidx) | 字体选择界面及其运行库，包括 Compose Runtime、Lifecycle、SavedState、NavigationEvent、Collection、Arch Core 与 Annotation | [Apache-2.0](licenses/Apache-2.0.txt)。保留各 JAR 内的许可文件 |
| [Kotlin](https://github.com/JetBrains/kotlin)、[Coroutines](https://github.com/Kotlin/kotlinx.coroutines)、[Serialization](https://github.com/Kotlin/kotlinx.serialization) 与 [AtomicFU](https://github.com/Kotlin/kotlinx-atomicfu) | JVM 标准库、协程、序列化与原子操作 | [Apache-2.0](licenses/Apache-2.0.txt) |
| [JBR API](https://github.com/JetBrains/JetBrainsRuntimeApi)、[JetBrains Annotations](https://github.com/JetBrains/java-annotations) 与 [JSpecify](https://github.com/jspecify/jspecify) | 桌面运行库的 API 与注解依赖 | [Apache-2.0](licenses/Apache-2.0.txt) |
| [Skiko](https://github.com/JetBrains/skiko/tree/v0.150.1) | Windows 和 Linux 绘制接口及原生运行库 | [Apache-2.0](licenses/Apache-2.0.txt)、[Skiko NOTICE](licenses/Skiko-NOTICE.txt) |
| [Skia](https://github.com/JetBrains/skia/tree/m150-1f14f1166a) | Skiko 原生运行库使用的绘制引擎 | [BSD-3-Clause](licenses/Skia-LICENSE.txt) 与下列原生依赖声明 |
| [MiSans VF](https://hyperos.mi.com/font/download)，小米 | Windows 和 Linux 的默认歌词与界面字体 | [MiSans 字体许可](licenses/MiSans-License.pdf)。保留字体署名及协议，单独分发字体受该协议限制 |

Skiko 原生运行库的许可材料见 [licenses/skia/](licenses/skia/)，涵盖 ICU（包括 Windows 的 `icudtl.dat`）、HarfBuzz、FreeType、D3D12 Memory Allocator、Wuffs、libpng、libjpeg-turbo、libwebp、zlib 与 Expat。[Skiko 链接配置](https://github.com/JetBrains/skiko/blob/v0.150.1/skiko/build.gradle.kts)、[Skia 依赖修订](https://github.com/JetBrains/skia/blob/m150-1f14f1166a/DEPS)

This software is based in part on the work of the Independent JPEG Group. The Linux rendering library is based in part on the work of the FreeType Team.

## 宿主与系统依赖

SPW 提供 Workshop API、PF4J 和 JNA。表中版本为插件使用的编译依赖，运行时由宿主提供。

| 项目 | 编译版本 | 许可材料 |
| --- | --- | --- |
| [SPW Workshop API](https://github.com/Moriafly/spw-workshop-api)，Moriafly | 0.1.0-dev23 | [Apache-2.0](licenses/Apache-2.0.txt) |
| [PF4J](https://github.com/pf4j/pf4j)，Decebal Suiu | 3.12.0 | [Apache-2.0](licenses/Apache-2.0.txt) |
| [JNA / JNA Platform](https://github.com/java-native-access/jna/tree/5.17.0) | 5.17.0 | [双许可声明](licenses/JNA-LICENSE.txt)、[第三方声明](licenses/JNA-THIRD-PARTY.txt)、[libffi 许可](licenses/JNA-libffi-LICENSE.txt) |

Java 与各平台的系统组件由宿主或操作系统提供。GNOME 扩展使用桌面环境的 Shell 和 Mutter API。KWin 配套模块在目标系统上使用本机 KWin、Qt 与 libepoxy 构建。Windows 桌面采集 DLL 使用 MSVC 静态链接 C/C++ 运行库。

## 分发

插件 `.spmod` 根目录包含 `LICENSE`、本文件及 `licenses/`。`source/` 包含插件源码、构建材料和 Jaudiotagger 源码。重新分发或修改时，应保留适用的署名、许可证和修改说明，按各自许可提供对应源码，并保留接收者对 CC BY-SA 内容的许可权利。项目在适用法律允许的范围内按原样提供。
