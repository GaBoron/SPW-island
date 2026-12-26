# 回归检查

按[开发指南](../docs/development.md#构建与分发)准备 Windows 构建环境，在仓库根目录运行以下命令。

```powershell
.\gradlew.bat regressionTest --no-daemon
```

`test` 和 `check` 也会运行这些检查。首次运行需要下载构建依赖；检查本身不联网、不连接 SPW、不写真实配置。使用 Kotlin 标准库断言，无额外测试框架；标准 `test` 任务只委托 `regressionTest`，自身的 JUnit 发现阶段显示 `SKIPPED`。构建输出留在忽略的 `build/`。

- 配置监听模拟读取中的连续宿主通知，检查合并、部分写入后的重试和关闭，不接触实际配置文件。
- 播放时钟覆盖速率估计、回调间隔与抖动、跳转、暂停恢复、显式速率范围和重置。
- 多行歌词对照逐行扫描结果，验证重叠、空档、回调领先、跳转和歌词替换。
- 歌词翻译与空耳过滤可用 `.\gradlew.bat regressionTest --args="--lyrics-translation" --no-daemon` 单独检查，使用合成歌词和隔离 MBeanServer 覆盖无宿主歌词时的完整快照、TTML 和 SPL 逐字时间、翻译与音译分离、偏移、外部曲目身份、切歌、低性能刷新间隔、接口重启和回退。
- 歌词预热检查当前行优先级、同一时间开始的行序、性能档限制，以及跳转后能否及时停止旧任务。
- 频谱使用模拟时钟，验证窗口隐藏与恢复、暂停、设置切换和关闭时的采集启停。
- 在 x64 开发者 PowerShell 中运行 `cl /nologo /std:c++20 /EHsc /O2 /W4 "/Fo$env:TEMP\SpectrumRegression.obj" "/Fe$env:TEMP\SpectrumRegression.exe" test/SpectrumRegression.cpp`，编译成功后运行 `& "$env:TEMP\SpectrumRegression.exe"`。合成信号覆盖四个频段、反相声道、分包、静音与重置，无需音频设备。
- 帧调度和逐字动效可用 `.\gradlew.bat regressionTest --args="--engine" --no-daemon` 单独检查。测试加载随包的 C++ 引擎，检查帧节奏补偿、等待替换、关闭唤醒、长音曲线与 Skia 离屏像素。支持 Direct3D 12 的 Windows 设备还可用 `--args="--engine-gpu"` 检查 GPU 离屏逐字动效、跳转与稳定后的画面。
- 使用 `.\gradlew.bat regressionTest --args="--lyrics-benchmark" --no-daemon` 测量 Direct3D 12 离屏歌词提交和等待 GPU 完成的耗时，覆盖短句、滚动长句和逐词裁剪。用 `--args="--lyrics-benchmark record D:/temp/lyrics"` 将参考帧写到仓库外的空目录，同一设备和驱动下把 `record` 换成 `compare` 可逐帧核对像素。计时不含字形准备、像素回读、桌面合成和宿主回调。
- 字体检查覆盖 DirectWrite 字重匹配、缺失字体、组合字符回退、双行歌词、字重切换、缩放和重新打开后的离屏像素。
- 悬停隐藏使用离屏绘制，检查透明清屏、指针失联、快速反向与恢复预热。
- 背景材质通过 Skia 离屏绘制检查浅色经典背景的逐字高亮、翻译、进度和队列配色。另检查高斯模糊的前景透明度、描边与播放进度，以及液态玻璃的填充和歌词对比度。这些检查无需 GPU 或桌面采集权限。
- 流光背景通过合成封面检查普通模式的居中裁切、连续帧、快速切歌、注水透明度和静态回退。默认使用 Skia 软件离屏绘制。Windows 上可运行 `.\gradlew.bat regressionTest --args="--flow-gpu" --no-daemon`，在 Direct3D 12 离屏环境检查相同行为。

在交互式 Windows 桌面运行 `.\gradlew.bat regressionTest --args="--windows-overlay" --no-daemon`，用独立的透明测试窗口检查置顶、穿透、窗口状态采样和句柄失效处理。测试还会启动只读系统界面监听，检查两档性能模式下的启停和快速退出。

Windows 11 上开启系统透明效果后，可单独运行 `.\gradlew.bat regressionTest --args="--windows-blur" --no-daemon`。测试会短暂显示黑白底图和透明词岛，读取测试区域的像素，检查原生模糊范围、隐藏恢复和桌面裁片请求数。运行时请勿遮挡测试窗口。

实际音频采集、宿主回调和桌面显示需在对应环境验收。在 Windows 上持续播放并开启液态玻璃，保持鼠标悬停至词岛完全收起。在完整的隐藏采样周期内，诊断快照中 `window/observed_state` 的 `frameProgress` 应仍有 EDT 检查，新增绘制帧和桌面裁片请求均应为零。移开鼠标后应显示当前歌词并恢复玻璃效果。

## Windows 共享纹理

在支持 D3D11、D3D12 和共享栅栏的机器上，从仓库根目录用 x64 开发者 PowerShell 单独运行。需要 MSVC 和带 C++/WinRT 的 Windows SDK。

```powershell
$out = Join-Path $env:TEMP ([guid]::NewGuid().ToString())
cl /nologo /std:c++20 /EHsc /O2 /W4 /DNOMINMAX /DWIN32_LEAN_AND_MEAN /utf-8 "/Fo$out.obj" "/Fe$out.exe" test/DesktopReadbackRegression.cpp /link windowsapp.lib d3d11.lib d3d12.lib dxgi.lib
if ($LASTEXITCODE -eq 0) { & "$out.exe" }
```

测试用变色纹理填满三个槽位，检查背压、最新帧选择、尺寸变化、重置和 CPU 回退，再从独立队列读回先前保留的快照，逐像素检查旧帧。合成 scRGB FP16 裁片覆盖白位变化、高光层次、超色域颜色、重复帧过滤和 GPU / CPU 像素一致性。测试不采集桌面，无需 HDR 显示器。

宿主验收时开启液态玻璃，在动态背景上移动词岛并调整尺寸，检查画面连续性和 GPU 传输状态。在 HDR 屏上切换系统 HDR、调整“SDR 内容亮度”，检查“关于与状态”中的白位、词岛和辅助窗口的背景及歌词可读性。混合双屏可将词岛从一块屏幕移入另一块，确认进入单屏后恢复对应的玻璃效果。
