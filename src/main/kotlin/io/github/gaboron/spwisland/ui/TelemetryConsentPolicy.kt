// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import io.github.gaboron.spwisland.core.IslandSettings
import io.github.gaboron.spwisland.core.SettingsStore

internal data class PrivacySection(val title: String, val body: String)

/** Pure consent state and formal summary clauses matching docs/privacy.md. */
internal object TelemetryConsentPolicy {
    const val EFFECTIVE_DATE = "2026-12-22"
    const val TITLE = "隐私条款与匿名遥测"
    const val RECOMMENDATION_TITLE = "推荐开启匿名遥测，帮助改进灵动词岛"
    const val RECOMMENDATION_BODY =
        "本插件核心功能完全本地运行，遥测默认关闭。开启匿名遥测能帮助开发者及时发现渲染降级、设备丢失、帧率卡顿及不同显卡 / 系统环境下的兼容性问题。您可随时在「SPW 插件设置 → 隐私与诊断」中关闭。"

    const val COLLECTED_SUMMARY =
        "• 基础信息：随机匿名安装 ID（独立于配置文件）、UTC 日期、插件与 SPW 版本、安装渠道（Steam / Microsoft Store / 其他）。\n" +
        "• 运行环境：Windows 版本、规范化 GPU 型号（保留桌面版与 Laptop GPU 区分，不含序列号或硬件标识）、刷新率、DPI 缩放、HDR 状态、渲染方式与桌面捕获路径。\n" +
        "• 使用情况：启动次数、有效运行时长、词岛显示时长及核心功能的启用 / 实际使用状态。\n" +
        "• 性能指标：初始化与首帧耗时，普通 / 液态玻璃模式各自的帧耗时分布与掉帧数（低性能模式停用性能分布采样）。\n" +
        "• 稳定性：异常与渲染降级次数；严重故障每安装每日最多即时尝试上报 1 次。"

    const val NEVER_COLLECTED_SUMMARY =
        "• 绝不收集歌曲名、歌手、专辑、歌词正文、翻译、封面或播放队列内容。\n" +
        "• 绝不收集文件路径、用户名、计算机名、设备序列号、硬件指纹、点击轨迹或完整配置文件。\n" +
        "• 绝不上传原始本地日志或异常堆栈文本。\n" +
        "• 绝不保存客户端 IP 地址或其摘要。"

    val SECTIONS: List<PrivacySection> = listOf(
        PrivacySection(
            "1. 正常使用时的本地数据与系统权限",
            "默认状态下不向开发者发送任何数据。曲目、歌词与本地封面（LIBRARY_READ）、音频频谱（仅限当前 SPW 进程树，不录音不保存）、液态玻璃桌面捕获（仅实时渲染，不截图不保存）、全屏/悬停/穿透状态、播放队列、快捷键（KEY_BINDINGS）、SPW 播放页状态（CLASS_TRANSFORM）、字体列表与配置文件（island.json）均仅在本地处理。若外部播放插件提供 http(s) 远程封面，插件仅在内存中直连拉取显示（上限 8 MB，禁止重定向）。"
        ),
        PrivacySection(
            "2. 本地日志说明",
            "本地运行日志保存于 %LOCALAPPDATA%\\spw-island\\logs\\（保留 10 天 / 上限 64 MiB，自动脱敏），不会自动上传。「导出诊断包」仅在本地生成，分享前请自行检查内容。"
        ),
        PrivacySection(
            "3. 上报频率与数据保留期",
            "开启遥测后，日内数据仅在本地汇总，跨 UTC 日后尽量每日提交一次（常规约 0.8–1.1 KB）；离线最多缓存 14 份 / 64 KB 并限制重试。含匿名安装 ID 的详细报告最多保留 14 天并自动清理，长期仅保留不含安装 ID 的每日汇总统计，且对低样本组合进行合并隐藏，不对外暴露原始记录。"
        ),
        PrivacySection(
            "4. 关闭即删除",
            "关闭遥测开关后，插件立即停止采集与上报，并删除本地安装 ID、统计缓存与所有待发送数据；若暂无法删净，将自动重试，在彻底清除前拒绝重新开启。再次开启时生成全新随机 ID。"
        )
    )

    fun shouldPromptOnStartup(settings: IslandSettings): Boolean =
        !settings.telemetryPrompted && !settings.telemetryEnabled

    /**
     * Persist dialog result without overwriting `telemetry_enabled` when dismissed via close/Esc.
     * Explicit accept/decline writes both `telemetry_prompted` and the chosen consent flag.
     */
    fun applyDialogDecision(store: SettingsStore, enableTelemetry: Boolean?) {
        if (!store.read().telemetryPrompted) {
            store.set("telemetry_prompted", true)
        }
        if (enableTelemetry != null) {
            store.set("telemetry_enabled", enableTelemetry)
        }
    }
}
