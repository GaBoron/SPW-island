# 开发指南

[← 文档首页](README.md)

用户操作见 [使用与设置](usage.md)，提交要求见 [贡献指南](../CONTRIBUTING.md)。

## 架构

插件通过 SPW Workshop API 接收播放和歌词状态，转换为稳定快照后交给界面。

```text
SPW → host/ → core/ → ui/
            └─ platform/
```

| 模块 | 责任 |
| --- | --- |
| `core/` | 播放、歌词和设置模型，不依赖宿主或图形平台 |
| `host/` | SPW 接口、权限、配置和插件生命周期 |
| `ui/` | 布局、绘制、动画和交互 |
| `platform/` | 原生窗口、音频和桌面集成 |
| `diagnostics/` | 日志、后台任务异常和诊断导出 |

界面运行在 SPW JVM 中，使用 Skia / Direct3D，GPU 不可用时回退到兼容绘制。

## 代码地图

| 修改范围 | 主要入口 |
| --- | --- |
| 插件生命周期与 SPW 回调 | `IslandPlugin`、`IslandRuntime`、`IslandPlaybackExtension` |
| 播放时间与歌词数据 | `PlaybackTimeline`、`PlaybackHeartbeatRecovery`、`TrackMetadataLoader` |
| 歌词布局与逐字动效 | `ActiveLyrics`、`IslandLyricsLayout`、`LyricPainter`、`AmllMotion`、`longtone/` |
| 窗口、轮廓与拖动 | `IslandWindow`、`IslandPlacement`、`IslandGeometry`、`IslandHoverGeometry` |
| 帧调度与逐字动效 | `IslandFrameClock`、`IslandFrameScheduler`、`WindowsFrameQueue`、`LyricMotionBatch`、`native/engine/` |
| GPU 绘制 | `ui/gpu/IslandGpuRenderer`、`IslandGpuScene`、`IslandGpuResources` |
| 桌面背景材质 | `WindowsGaussianBlur`、`IslandGlassShaders`、`LiquidGlassSurface`、`native/glass/` |
| 播放控制、队列与音量 | `PlaybackProgress`、`HostPlaybackQueue`、`HostQueueEntries`、`IslandVolumeFeedback`、`HostVolumeControl` |
| 封面、频谱与配色 | `LocalTrackMetadata`、`SpectrumSource`、`ProcessSpectrum`、`IslandPalette` |
| 设置与字体 | `IslandSettings`、`HostSettings`、`IslandConfigFile`、`ComposeFontPickerWindow` |
| 菜单与状态 | `IslandMenu`、`IslandRuntimeStatus`、`diagnostics/` |
| 宿主播放页与焦点 | `HostPlayerVisibility`、`HostPlayerTarget` |

## 状态、线程与资源

宿主 API 限于 `host/` 边界。SPW 回调应尽快返回；文件、音频和字形准备在有界后台任务中完成，Swing 操作回到所属 EDT。

`spw-island-engine.dll` 通过 JNI 接收每帧的等待时长和请求序号。C++ 在插件的工作线程上等待，新的请求和关闭操作可打断等待。EDT 只执行最新序号的回调。低性能模式和隐藏状态使用普通等待。

Skia 绘制逐字歌词时，`LyricMotionBatch` 按行传入时间、字形簇数量和长音标记。C++ 将位移、缩放和发光强度写入可复用缓冲区，指针只在调用期间有效。低性能模式跳过逐字动效。原生引擎不可用时自动使用 JVM 调度和 Kotlin 动效；在启动 SPW 时添加 JVM 参数 `-Dspw.island.nativeEngine=false` 可强制使用这两条回退路径。

窗口诊断中的 `frameQueue` 和 `lyricMotion` 分别记录调度与逐字动效后端。`native` 表示 C++，`jvm` 表示 JVM，`unused` 表示当前绘制场景尚未使用逐字动效。

外部音源通过进程内 JMX 接入，可提供曲目、播放时钟、封面、歌词与受身份保护的控制。已进入 SPW 播放链路的来源也会通过播放回调和有界的媒体项核对自动识别。音源可在快照发布 `playbackMode`（`sequential`、`repeatAll`、`repeatOne`、`shuffle`），并通过 `control(sessionId, trackRevision, uri, "mode", value)` 接收 0–3 的目标模式。未提供该字段时禁用外部模式切换。插件接入步骤、数据字段和生命周期见 [外部播放 API](https://github.com/GaBoron/SPW-Lyrics/blob/main/docs/external-playback-api.md)。

`PerformanceProfile` 集中管理标准和低性能预算。渲染、采集和辅助进程须随隐藏、停用及关闭释放资源。诊断经 `IslandLog` 统一记录；日志清理保护活动文件，诊断导出不复制媒体、用户设置或宿主日志。

新增设置同时检查 `IslandSettings`、`IslandSettingsDefaults`、`HostSettings` 和 `src/main/resources/preference_config.json`，保持已有配置兼容。

## 平台集成

### 高斯模糊

`WindowsGaussianBlur` 将词岛轮廓转换为窗口内的物理像素坐标。`GaussianBackdrop.cpp` 用同一路径裁剪 Windows 合成器的 HostBackdropBrush，放在 Skiko 子窗口下方。桌面变化由系统处理，轮廓和透明度不变时无需提交。原生画刷不提供像素回读，歌词使用固定描边。

### 液态玻璃

Windows 的 `WindowsDesktopBackdrop` 对接 `native/glass/` 中的原生桌面采样。`DesktopDisplay` 按屏幕读取 HDR 状态和 SDR 白位。SDR 直接复制 BGRA8 裁片，HDR 采集线性 scRGB FP16，由 `DesktopToneMap` 在 D3D11 上将裁片映射到 sRGB 编码的 BGRA8。共享纹理、CPU 中转、背景材质和歌词对比度使用相同的颜色约定。

GPU 路径按槽位复用同尺寸共享纹理。D3D12 复制队列等待 D3D11 写完，再复制到独立快照，完成后才能复用槽位。`WindowsGpuTextureImport` 只将快照交给 Skia。归还原生句柄时，Skia 可能仍在读取快照，因此每份快照只写一次。辅助窗口复用 `LiquidGlassSurface` 和 `SwingGlassMaterial`。

### 指针、托盘与音频

Windows 托盘使用 `native/Tray.cs`。频谱 helper 仅返回四频段数据；不可用时使用模拟频谱。

## 构建与分发

插件需在 Windows x64 构建，使用 JDK 25、MSVC x64 工具及 CRT、含 C++/WinRT 的 Windows SDK 和 .NET Framework 4.x 编译器。

```powershell
.\gradlew.bat plugin --no-daemon
```

产物为 `build/libs/spw-island-<版本>.spmod`，包含 Windows x64 组件、源码归档和许可材料。依赖、资源和打包规则见 `build.gradle.kts`；版本和项目地址见 `gradle.properties`。桌面集成改动需在 SPW 中验证。

第三方来源、修改记录与适用许可见 [第三方许可与署名](../THIRD_PARTY_NOTICES.md)。
