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
| `core/` | 播放、歌词和设置模型，调用 C++ 播放时钟和歌词索引 |
| `host/` | SPW 接口、权限、配置和插件生命周期 |
| `ui/` | 布局、绘制、动画和交互 |
| `platform/` | 原生窗口、音频和桌面集成 |
| `diagnostics/` | 日志、后台任务异常和诊断导出 |

主词岛通过 Skia / Direct3D 绘制。Swing 组件负责布局和输入，C++ 引擎负责帧调度、动画采样、轮廓生成和批量绘制。

字体窗口使用 Win32 接收输入，DirectWrite 枚举系统和用户安装的字体，Direct2D 绘制列表和选项。歌词和选择窗口共用 C++ 字体目录。按名称和字重匹配字形，缺字时检查整个字素簇的 Unicode 覆盖范围。`TextLayout` 使用选中的字形排版。预览复用词岛的 Skia 场景，仅在字体、文字或尺寸变化时生成单帧。SPW 播放页观察器通过宿主加载 Compose，插件只在编译时依赖其接口。Skiko 的 DLL 和 ICU 数据从 `native/skiko/` 加载。

## 代码地图

| 修改范围 | 主要入口 |
| --- | --- |
| 插件生命周期与 SPW 回调 | `IslandPlugin`、`IslandRuntime`、`IslandPlaybackExtension` |
| 播放时间与歌词数据 | `PlaybackTimeline`、`PlaybackClock`、`TrackMetadataLoader` |
| 歌词布局与绘制 | `ActiveLyrics`、`IslandLyricsLayout`、`IslandGpuLyrics`、`LyricWordTiming` |
| 窗口、轮廓与拖动 | `IslandWindow`、`IslandPlacement`、`IslandGeometry`、`IslandHoverGeometry` |
| 帧调度与动效 | `IslandFrameScheduler`、`WindowsFrameQueue`、`IslandTransitionMotion`、`LyricMotionBatch`、`native/engine/` |
| GPU 绘制 | `ui/gpu/IslandGpuRenderer`、`IslandGpuScene`、`IslandGpuResources` |
| 桌面背景材质 | `WindowsGaussianBlur`、`IslandGlassShaders`、`LiquidGlassSurface`、`native/glass/` |
| 播放控制、队列与音量 | `PlaybackProgress`、`HostPlaybackQueue`、`HostQueueEntries`、`IslandVolumeFeedback`、`HostVolumeControl` |
| 封面、频谱与配色 | `LocalTrackMetadata`、`SpectrumSource`、`ProcessSpectrum`、`IslandPalette` |
| 设置与字体 | `IslandSettings`、`HostSettings`、`IslandConfigFile`、`native/engine/ConfigWatch.cpp`、`WindowsFontPicker`、`native/engine/Fonts.cpp` |
| 菜单与状态 | `IslandMenu`、`IslandRuntimeStatus`、`diagnostics/` |
| 宿主播放页与焦点 | `HostPlayerVisibility`、`HostPlayerTarget` |

## 状态、线程与资源

宿主 API 限于 `host/` 边界。SPW 回调应尽快返回；文件、音频和字形准备在有界后台任务中完成，Swing 操作回到所属 EDT。

配置同步在同一个工作线程等待 SPW 通知和 Windows 目录变更。只处理目标文件，合并连续通知，原子替换后重新读取。目录不可用或文件未写完时定时重试，正常空闲时不轮询配置文件。

`PlaybackTimeline` 串行接收宿主回调，C++ 时钟负责倍速估算、跳转确认、心跳恢复和位置插值。多行模式下，`ActiveLyrics` 按歌词文档复用时间索引。`LyricIndex.cpp` 查询同时演唱的行号和下一次变化时间，文本与快照留在 Kotlin。

`spw-island-engine.dll` 通过 JNI 接收帧开始时间、目标间隔与请求序号。C++ 根据上一帧的截止时间补偿轻微延迟，换频或卡顿后重新计时。新的请求和关闭操作可打断工作线程上的等待。EDT 只执行最新序号的回调。精确计时期间，线程节能策略只在绘制范围内临时调整。低性能模式和隐藏状态使用普通等待。

`LyricWordTiming` 仅对有真实逐字时间的歌词判定长音。排版时按行保存标记，绘制时连同时间和字形簇数量一起传给原生引擎。C++ 将位移、缩放和发光强度写入可复用缓冲区。窗口、播放控件、队列、音量和进度的过渡各自保存位置与速度，反向时继承当前速度。缓冲区指针只在调用期间有效。

`native/engine/Outline.cpp` 生成词岛、刘海、播放控件和队列的贝塞尔曲线。`IslandOutline` 将每条轮廓转为独立的双精度路径，供绘制、玻璃材质和鼠标命中测试共用。

绘制线程通过 `NativeDraw` 向 Skia 批量提交逐字歌词、播放按钮和队列。字形就绪前按逻辑选区裁剪，字形就绪后按实际墨迹范围保留可见的描边和发光。每个场景独立管理画笔，长音的高斯模糊遮罩随字形路径缓存和释放。逐字高亮的渐变直接在原生批次内创建。外部传入的路径和描边画笔仅在调用期间借用。升级 Skiko 时需核对 `native/engine/Skiko.cpp` 中的 JNI 签名和原生导出，并运行 [离屏绘制测试](../test/README.md)。

`PerformanceProfile` 集中管理标准和低性能预算。渲染、采集和辅助进程须随隐藏、停用及关闭释放资源。诊断经 `IslandLog` 统一记录；日志清理保护活动文件，诊断导出不复制媒体、用户设置或宿主日志。

新增设置同时检查 `IslandSettings`、`IslandSettingsDefaults`、`HostSettings` 和 `src/main/resources/preference_config.json`，保持已有配置兼容。

`HostSettings` 按字段读取配置。旧位置的水平中心和顶部坐标对应上中锚点，已有有效锚点时优先使用当前坐标。拖动位置和字体选择由插件保存，合并 SPW 设置表单的更改时要保留这两项，避免旧表单覆盖最近的选择。

## 平台集成

### 高斯模糊

`WindowsGaussianBlur` 将词岛轮廓转换为窗口内的物理像素坐标。`GaussianBackdrop.cpp` 用同一路径裁剪 Windows 合成器的 HostBackdropBrush，放在 Skiko 子窗口下方。桌面变化由系统处理，轮廓和透明度不变时无需提交。原生画刷不提供像素回读，歌词使用固定描边。

### 液态玻璃

Windows 的 `WindowsDesktopBackdrop` 对接 `native/glass/` 中的原生桌面采样。`DesktopDisplay` 按屏幕读取 HDR 状态和 SDR 白位。SDR 直接复制 BGRA8 裁片，HDR 采集线性 scRGB FP16，由 `DesktopToneMap` 在 D3D11 上将裁片映射到 sRGB 编码的 BGRA8。共享纹理、CPU 中转、背景材质和歌词对比度使用相同的颜色约定。

GPU 路径按槽位复用同尺寸共享纹理。D3D12 复制队列等待 D3D11 写完，再复制到独立快照，完成后才能复用槽位。`WindowsGpuTextureImport` 只将快照交给 Skia。归还原生句柄时，Skia 可能仍在读取快照，因此每份快照只写一次。辅助窗口复用 `LiquidGlassSurface` 和 `SwingGlassMaterial`。

### 窗口、托盘与音频

`Overlay.cpp` 负责置顶、穿透、全屏检测及窗口状态采样。`SystemUi.cpp` 在独立线程上监听系统界面变化，停用时注销事件监听。Kotlin 通过 `PerformanceProfile` 控制定期复查间隔。

`native/tray/Tray.cpp` 在独立进程中注册 Windows 托盘图标，向插件转发双击和菜单事件。安装路径与图标 GUID 共同决定托盘身份，需保持稳定。

`ProcessSpectrum` 在插件音频线程上调用 WASAPI，只采集当前进程树的音频。C++ 在内存中计算四频段能量，向 JVM 返回四个浮点数。低性能模式停用采集，改用模拟频谱。

## 构建与分发

插件需在 Windows x64 构建，使用 JDK 25、MSVC x64 工具及 CRT、含 C++/WinRT 的 Windows SDK。

```powershell
.\gradlew.bat plugin --no-daemon
```

产物为 `build/libs/spw-island-<版本>.spmod`，包含 Windows x64 组件、源码归档和许可材料。依赖、资源和打包规则见 `build.gradle.kts`；版本和项目地址见 `gradle.properties`。桌面集成改动需在 SPW 中验证。

第三方来源、修改记录与适用许可见 [第三方许可与署名](../THIRD_PARTY_NOTICES.md)。
