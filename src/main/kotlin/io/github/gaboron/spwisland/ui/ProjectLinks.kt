// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.ui

import java.awt.Desktop
import java.net.URI
import java.util.Properties

object ProjectLinks {
    val sponsor: URI = URI("https://afdian.com/a/gaboron")
    val source: URI by lazy {
        val properties = Properties()
        checkNotNull(javaClass.getResourceAsStream("/project.properties")).use { properties.load(it) }
        URI(properties.getProperty("source.url"))
    }
    val privacy: URI by lazy {
        URI("${source.toString().trimEnd('/')}/blob/main/docs/privacy.md")
    }
    val feedback: URI by lazy {
        URI("${source.toString().trimEnd('/')}/issues/new/choose")
    }
    fun openSource() = open(source)
    fun openFeedback() = open(feedback)
    fun openSponsor() = open(sponsor)
    fun openPrivacy() = open(privacy)

    private fun open(uri: URI) {
        check(Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            "无法打开浏览器，请访问：$uri"
        }
        Desktop.getDesktop().browse(uri)
    }
}
