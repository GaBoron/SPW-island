// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposePanel
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moriafly.salt.ui.Button
import com.moriafly.salt.ui.ButtonAppearance
import com.moriafly.salt.ui.ControlSize
import com.moriafly.salt.ui.SaltConfigs
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import io.github.gaboron.spwisland.diagnostics.IslandLog
import io.github.gaboron.spwisland.platform.SystemTheme
import java.awt.Dialog
import java.awt.Dimension
import java.awt.Window
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.WindowConstants

/**
 * First-run privacy policy & opt-in telemetry dialog rendered with host SaltUI + Compose.
 * Strictly isolated from core startup: any host runtime/binary mismatch is caught and logged.
 */
internal class TelemetryConsentDialog(
    private val owner: Window?,
    private val onDecision: (enableTelemetry: Boolean) -> Unit,
    private val onOpenFullPolicy: () -> Unit,
    private val report: (Throwable) -> Unit
) : AutoCloseable {
    private var dialog: JDialog? = null
    private var decided = false

    fun show(currentEnabled: Boolean) {
        check(SwingUtilities.isEventDispatchThread())
        dialog?.let { existing ->
            if (existing.isVisible) {
                existing.toFront()
                existing.requestFocus()
                return
            }
            existing.dispose()
            dialog = null
        }
        decided = false
        try {
            val useDark = !SystemTheme.isLight()
            val window = JDialog(owner, TelemetryConsentPolicy.TITLE, Dialog.ModalityType.MODELESS).apply {
                setIconImage(ApplicationIdentity.icon)
                defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
                isResizable = true
                minimumSize = Dimension(520, 480)
                preferredSize = Dimension(600, 660)
                addWindowListener(object : WindowAdapter() {
                    override fun windowClosing(event: WindowEvent) {
                        finish(currentEnabled)
                    }
                    override fun windowClosed(event: WindowEvent) {
                        if (dialog === event.component) dialog = null
                    }
                })
                rootPane.registerKeyboardAction(
                    { finish(currentEnabled) },
                    KeyStroke.getKeyStroke("ESCAPE"),
                    JComponent.WHEN_IN_FOCUSED_WINDOW
                )
            }
            val composePanel = ComposePanel().apply {
                setContent {
                    SaltTheme(configs = SaltConfigs.default(isDarkTheme = useDark)) {
                        ConsentContent(
                            currentEnabled = currentEnabled,
                            onAccept = { finish(true) },
                            onDecline = { finish(false) },
                            onOpenPolicy = {
                                IslandLog.attempt("privacy", "open_policy_failed") { onOpenFullPolicy() }
                                    .onFailure(report)
                            }
                        )
                    }
                }
            }
            window.contentPane = composePanel
            window.pack()
            centerOnScreen(window)
            dialog = window
            window.isVisible = true
            window.toFront()
            window.requestFocus()
        } catch (error: Throwable) {
            IslandLog.failure("privacy", "saltui_dialog.failed", error)
            report(IllegalStateException("无法显示 SaltUI 隐私条款弹窗，可在插件设置中查看并切换遥测开关", error))
        }
    }

    private fun finish(enableTelemetry: Boolean) {
        if (!decided) {
            decided = true
            IslandLog.attempt("privacy", "save_decision_failed") { onDecision(enableTelemetry) }
                .onFailure(report)
        }
        val current = dialog
        dialog = null
        current?.dispose()
    }

    private fun centerOnScreen(window: JDialog) {
        val config = owner?.graphicsConfiguration ?: window.graphicsConfiguration
        val workArea = IslandPlacement.workArea(config)
        val width = window.width.coerceAtMost((workArea.width - 32).coerceAtLeast(360))
        val height = window.height.coerceAtMost((workArea.height - 32).coerceAtLeast(360))
        window.setSize(width, height)
        window.setLocation(
            workArea.x + (workArea.width - width) / 2,
            workArea.y + (workArea.height - height) / 2
        )
    }

    override fun close() {
        val current = dialog ?: return
        dialog = null
        decided = true
        current.dispose()
    }
}

@Composable
private fun ConsentContent(
    currentEnabled: Boolean,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    onOpenPolicy: () -> Unit
) {
    val colors = SaltTheme.colors
    val textStyles = SaltTheme.textStyles
    val shape = RoundedCornerShape(14.dp)
    val scroll = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .padding(20.dp)
    ) {
        Text(
            text = TelemetryConsentPolicy.TITLE,
            style = textStyles.largeTitle,
            color = colors.text
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "灵动词岛 for SPW · 生效日期 ${TelemetryConsentPolicy.EFFECTIVE_DATE}",
            style = textStyles.sub,
            color = colors.subText
        )
        Spacer(modifier = Modifier.height(14.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Recommendation banner
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(colors.highlight.copy(alpha = 0.12f))
                    .border(1.dp, colors.highlight.copy(alpha = 0.35f), shape)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = TelemetryConsentPolicy.RECOMMENDATION_TITLE,
                    style = textStyles.main.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.highlight
                )
                Text(
                    text = TelemetryConsentPolicy.RECOMMENDATION_BODY,
                    style = textStyles.paragraph.copy(fontSize = 13.sp, lineHeight = 19.sp),
                    color = colors.text
                )
            }

            PolicyCard(
                title = "开启后采集的数据（每日 UTC 汇总一次）",
                body = TelemetryConsentPolicy.COLLECTED_SUMMARY
            )
            PolicyCard(
                title = "绝不采集与绝不持久化的数据",
                body = TelemetryConsentPolicy.NEVER_COLLECTED_SUMMARY
            )
            for (section in TelemetryConsentPolicy.SECTIONS) {
                PolicyCard(title = section.title, body = section.body)
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Button(
                onClick = onOpenPolicy,
                text = "在线完整条款",
                appearance = ButtonAppearance.Plain,
                size = ControlSize.Regular
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onDecline,
                    text = if (currentEnabled) "关闭遥测" else "暂不开启",
                    appearance = ButtonAppearance.Subtle,
                    size = ControlSize.Regular
                )
                Button(
                    onClick = onAccept,
                    text = if (currentEnabled) "保持开启" else "开启匿名遥测（推荐）",
                    appearance = ButtonAppearance.Filled,
                    size = ControlSize.Regular
                )
            }
        }
    }
}

@Composable
private fun PolicyCard(title: String, body: String) {
    val colors = SaltTheme.colors
    val textStyles = SaltTheme.textStyles
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.subBackground)
            .border(1.dp, colors.stroke, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = title,
            style = textStyles.main.copy(fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp),
            color = colors.text
        )
        Text(
            text = body,
            style = textStyles.paragraph.copy(fontSize = 12.5.sp, lineHeight = 19.sp),
            color = colors.subText
        )
    }
}
