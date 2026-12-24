// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.core

import io.github.gaboron.spwisland.host.CurrentLyricsClient
import io.github.gaboron.spwisland.host.LyricsTranslationResolver
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.management.MBeanServerFactory
import javax.management.ObjectName
import javax.management.StandardMBean
import javax.management.openmbean.ArrayType
import javax.management.openmbean.CompositeData
import javax.management.openmbean.CompositeDataSupport
import javax.management.openmbean.CompositeType
import javax.management.openmbean.OpenType
import javax.management.openmbean.SimpleType

internal interface FakeCurrentLyricsMBean {
    fun getProtocolVersion(): Int
    fun getActive(): Boolean
    fun getSessionId(): String
    fun getSnapshot(): CompositeData?
}

private class FakeCurrentLyrics(
    private val protocolVersion: Int = 1,
    val active: AtomicReference<Boolean> = AtomicReference(true),
    val sessionId: AtomicReference<String> = AtomicReference("session-1"),
    val snapshot: AtomicReference<CompositeData?> = AtomicReference(null),
    val snapshotReads: AtomicInteger = AtomicInteger(0),
) : FakeCurrentLyricsMBean {
    override fun getProtocolVersion(): Int = protocolVersion
    override fun getActive(): Boolean = active.get()
    override fun getSessionId(): String = sessionId.get()
    override fun getSnapshot(): CompositeData? {
        snapshotReads.incrementAndGet()
        return snapshot.get()
    }
}

internal fun checkLyricsTranslation() {
    checkFallbackClassification()
    checkMatcherContracts()
    checkJmxClientAndResolver()
    checkTimelineRacesAndLowPerformance()
    println("Lyrics translation API, fallback, external identity, race and low-performance checks passed")
}

private fun row(start: Long, end: Long, main: String, sub: String? = null) =
    LyricLine(start, end, main, sub, emptyList())

private fun checkFallbackClassification() {
    // 1. Translation first, spaced Hangul-aligned romanization second.
    val transFirst = listOf(
        row(0, 3000, "별빛이 내려오면 함께", "星光降临时我们在一起\n别比伊  内料偶棉  汉给"),
        row(3000, 6000, "조용히 너를 불러본다", "悄悄呼唤着你的名字\n左永黑  诺而  不罗本达"),
        row(6000, 9000, "긴 밤을 지나 아침이 와", "穿过长夜黎明终会到来\n紧 班而 挤那 阿亲伊 哇"),
    )
    val resolvedTransFirst = ChineseTranslation.classifyDocument(transFirst)
    check(resolvedTransFirst.map { it.translation } == listOf(
        "星光降临时我们在一起",
        "悄悄呼唤着你的名字",
        "穿过长夜黎明终会到来",
    )) { "Expected translation-first lines preserved: ${resolvedTransFirst.map { it.translation }}" }

    // 2. Romanization first, translation second (order-independent!).
    val romFirst = listOf(
        row(0, 3000, "별빛이 내려오면 함께", "别比伊  内料偶棉  汉给\n星光降临时我们在一起"),
        row(3000, 6000, "조용히 너를 불러본다", "左永黑  诺而  不罗本达\n悄悄呼唤着你的名字"),
        row(6000, 9000, "긴 밤을 지나 아침이 와", "紧 班而 挤那 阿亲伊 哇\n穿过长夜黎明终会到来"),
    )
    val resolvedRomFirst = ChineseTranslation.classifyDocument(romFirst)
    check(resolvedRomFirst.map { it.translation } == listOf(
        "星光降临时我们在一起",
        "悄悄呼唤着你的名字",
        "穿过长夜黎明终会到来",
    )) { "Expected romanization-first to select translation: ${resolvedRomFirst.map { it.translation }}" }

    // 3. Romanization only (no real translation) with multi-space + syllable alignment.
    val romOnlyMultiSpace = listOf(
        row(0, 3000, "별빛이 내려오면 함께", "别比伊  内料偶棉  汉给"),
        row(3000, 6000, "조용히 너를 불러본다", "左永黑  诺而  不罗本达"),
        row(6000, 9000, "바람이 머무는 곳에서", "巴拉米  默姆嫩  勾塞搜"),
    )
    check(ChineseTranslation.classifyDocument(romOnlyMultiSpace).all { it.translation == null }) {
        "Expected multi-space Korean romanization-only lines suppressed"
    }

    // 4. Romanization only with single spaces and exact Hangul group/syllable counts.
    val romOnlySingleSpace = listOf(
        row(0, 3000, "별빛이 내려오면 함께", "别比伊 内料偶棉 汉给"),
        row(3000, 6000, "조용히 너를 불러본다", "左永黑 诺而 不罗本达"),
        row(6000, 9000, "너 없인 안 돼", "诺 欧新 安 堆"),
    )
    check(ChineseTranslation.classifyDocument(romOnlySingleSpace).all { it.translation == null }) {
        "Expected single-space syllable-aligned Korean romanization-only lines suppressed"
    }

    // 5. Mixed Latin + Han: pick translation when paired; preserve normal translation with Latin.
    val mixedLatinPaired = listOf(
        row(0, 3000, "오 baby 날 안아줘", "哦 baby  呐  啊呐左\n哦 baby 抱紧我"),
        row(3000, 6000, "내 tonight 여기 있어", "内 tonight  有给  伊搜\n今晚我就在这里"),
        row(6000, 9000, "더 가까이 와줘", "多 噶噶伊 哇左\n再靠近我一点"),
    )
    check(ChineseTranslation.classifyDocument(mixedLatinPaired).map { it.translation } == listOf(
        "哦 baby 抱紧我",
        "今晚我就在这里",
        "再靠近我一点",
    )) { "Expected mixed Latin/Han translation selected" }

    val mixedLatinNormalOnly = listOf(
        row(0, 3000, "오 baby 날 안아줘", "哦 baby 抱紧我"),
        row(3000, 6000, "내 tonight 여기 있어", "今晚 tonight 留在这里"),
    )
    check(ChineseTranslation.classifyDocument(mixedLatinNormalOnly).map { it.translation } == listOf(
        "哦 baby 抱紧我",
        "今晚 tonight 留在这里",
    )) { "Normal translation keeping Latin words must not be suppressed" }

    // 6. Normal bilingual translation (non-Han romanization + Chinese translation).
    val bilingual = listOf(
        row(0, 3000, "별빛이 내려오면", "byeorbichi naeryeoomyeon\n星光降临时"),
        row(3000, 6000, "조용히 불러본다", "星光落下的夜\njoyonghi bulleobonda"),
        row(6000, 9000, "愛している", "あいしている\n我爱着你"),
    )
    check(ChineseTranslation.classifyDocument(bilingual).map { it.translation } == listOf(
        "星光降临时",
        "星光落下的夜",
        "我爱着你",
    ))

    // 7. Mixed doc: mostly 2-line [rom, trans], one row with only strong rom, one with only trans.
    val mixedDoc = listOf(
        row(0, 3000, "별빛이 내려오면 함께", "别比伊  内料偶棉  汉给\n星光降临时我们在一起"),
        row(3000, 6000, "조용히 너를 불러본다", "左永黑  诺而  不罗本达\n悄悄呼唤着你的名字"),
        row(6000, 9000, "바람이 머무는 곳에서", "巴拉米  默姆嫩  勾塞搜"),
        row(9000, 12000, "영원히 기억해", "永远记得"),
    )
    check(ChineseTranslation.classifyDocument(mixedDoc).map { it.translation } == listOf(
        "星光降临时我们在一起",
        "悄悄呼唤着你的名字",
        null,
        "永远记得",
    )) { "Expected lone strong romanization suppressed while lone normal translation preserved" }

    // 8. Conservative safety when evidence is insufficient.
    val singleUnspacedShort = listOf(row(0, 3000, "사랑해", "撒浪黑"))
    check(ChineseTranslation.classifyDocument(singleUnspacedShort).first().translation == "撒浪黑")

    val normalKoreanSingleClauseSpace = listOf(
        row(0, 3000, "별빛이 내려오면 함께", "星光降临 一起走吧"),
        row(3000, 6000, "조용히 너를 불러본다", "悄悄地 呼唤着你"),
    )
    check(ChineseTranslation.classifyDocument(normalKoreanSingleClauseSpace).map { it.translation } == listOf(
        "星光降临 一起走吧",
        "悄悄地 呼唤着你",
    ))

    val typoDoubleSpaceInNormalSong = listOf(
        row(0, 3000, "별빛이 내려오면 함께", "星光降临  一起走吧"),
        row(3000, 6000, "조용히 너를 불러본다", "悄悄呼唤着你"),
        row(6000, 9000, "긴 밤이 지나면", "长夜过去之后"),
        row(9000, 12000, "아침이 찾아와", "黎明就会到来"),
    )
    check(ChineseTranslation.classifyDocument(typoDoubleSpaceInNormalSong).first().translation == "星光降临  一起走吧")

    val ambiguousTwoCandidates = listOf(
        row(0, 3000, "Hello world", "你好世界\n您好世界"),
        row(3000, 6000, "Good night", "晚安朋友\n祝你晚安"),
    )
    check(ChineseTranslation.classifyDocument(ambiguousTwoCandidates).map { it.translation } == listOf(
        "你好世界",
        "晚安朋友",
    ))

    val englishMainSpacedChinese = listOf(
        row(0, 3000, "I love you", "我 爱 你"),
        row(3000, 6000, "You are mine", "你 属 于 我"),
    )
    check(ChineseTranslation.classifyDocument(englishMainSpacedChinese).map { it.translation } == listOf(
        "我 爱 你",
        "你 属 于 我",
    ))

    // Standalone select() without document context still preserves single line and prefers prose on clear pair.
    check(ChineseTranslation.select("你好世界") == "你好世界")
    check(ChineseTranslation.select("别比伊  内料偶棉  汉给\n星光降临时我们在一起") == "星光降临时我们在一起")
    check(ChineseTranslation.select("你好世界\n您好世界") == "你好世界")
}

private fun checkMatcherContracts() {
    val hostTrack = AuthoritativeTrackIdentity.host(
        trackId = "id-1",
        path = "C:/Music/sample.flac",
        title = "Sample Track",
        artist = "Artist A / Artist B",
        durationMs = 180_000L,
    )
    val snapshotTrack = AuthoritativeTrackIdentity.host(
        trackId = "id-1",
        path = "file:///C:/Music/sample.flac",
        title = "Sample Track",
        artist = "Artist A, Artist B",
        durationMs = 180_500L,
    )
    check(LyricsTranslationMatcher.matchesTrack(hostTrack, snapshotTrack))
    check(!LyricsTranslationMatcher.matchesTrack(hostTrack, snapshotTrack.copy(path = "C:/Music/other.flac")))
    check(!LyricsTranslationMatcher.matchesTrack(hostTrack, snapshotTrack.copy(trackId = "id-2")))
    check(!LyricsTranslationMatcher.matchesTrack(hostTrack, snapshotTrack.copy(title = "Other")))
    check(!LyricsTranslationMatcher.matchesTrack(hostTrack, snapshotTrack.copy(durationMs = 200_000L)))

    val externalTrack = AuthoritativeTrackIdentity.external(
        provider = "spotify",
        uri = "spotify:track:abc",
        sessionId = "ext-session-1",
        trackRevision = 4L,
        objectName = "dev.gaboron.spw:provider=spotify,type=ExternalPlayback,version=1",
        title = "External Song",
        artist = "Ext Artist",
        durationMs = 200_000L,
    )
    check(!LyricsTranslationMatcher.matchesTrack(hostTrack, externalTrack))
    check(!LyricsTranslationMatcher.matchesTrack(externalTrack, hostTrack))
    check(LyricsTranslationMatcher.matchesTrack(externalTrack, externalTrack.copy()))
    check(!LyricsTranslationMatcher.matchesTrack(externalTrack, externalTrack.copy(playbackTrackRevision = 5L)))
    check(!LyricsTranslationMatcher.matchesTrack(externalTrack, externalTrack.copy(playbackSessionId = "ext-session-2")))
    check(!LyricsTranslationMatcher.matchesTrack(externalTrack, externalTrack.copy(playbackUri = "spotify:track:def")))
    check(!LyricsTranslationMatcher.matchesTrack(externalTrack, externalTrack.copy(playbackObjectName = "other")))

    // Authoritative API wins over fallback; empty authoritative translation NEVER uses romanization!
    val offsetMs = 1500L
    val rawShifted = listOf(
        row(1500, 4500, "별빛이 내려오면", "别比伊  内料偶棉\n真正的翻译"),
        row(4500, 7500, "조용히 불러본다", "左永黑  不罗本达"),
        row(11500, 14500, "별빛이 내려오면", "别比伊  内料偶棉\n第二次副歌翻译"),
        row(21500, 24500, "미매칭 라인", "米买亲  拉因\n回退识别的翻译"),
    )
    val apiSnapshot = AuthoritativeLyricsSnapshot(
        sessionId = "session-1",
        revision = 10L,
        trackRevision = 1L,
        trackKey = "k1",
        track = snapshotTrack,
        status = "ready",
        updating = false,
        offsetMs = offsetMs,
        lines = listOf(
            AuthoritativeLyricLine(0, 3000, "별빛이 내려오면", "官方第一句翻译", "别比伊  内料偶棉"),
            AuthoritativeLyricLine(3000, 6000, "조용히 불러본다", "", "左永黑  不罗本达"),
            AuthoritativeLyricLine(10000, 13000, "별빛이 내려오면", "官方第二遍副歌", "别比伊  内料偶棉"),
        ),
    )
    val shiftedResult = LyricsTranslationMatcher.resolve(rawShifted, hostTrack, apiSnapshot)
    check(shiftedResult.matchedTrack && shiftedResult.usedAuthoritativeApi && shiftedResult.matchedLines == 3)
    check(shiftedResult.lines.map { it.translation } == listOf(
        "官方第一句翻译",
        null, // Authoritative empty translation must NOT fall back to romanization or raw pureSubText.
        "官方第二遍副歌",
        "回退识别的翻译", // Unmatched line falls back to conservative local classification.
    )) { "Unexpected shifted API resolution: ${shiftedResult.lines.map { it.translation }}" }

    // Unshifted host timestamps also match when offsetMs != 0.
    val rawUnshifted = listOf(
        row(0, 3000, "별빛이 내려오면", "别比伊  内料偶棉"),
        row(3000, 6000, "조용히 불러본다", "左永黑  不罗本达"),
        row(10000, 13000, "별빛이 내려오면", "别比伊  内料偶棉"),
    )
    val unshiftedResult = LyricsTranslationMatcher.resolve(rawUnshifted, hostTrack, apiSnapshot)
    check(unshiftedResult.lines.map { it.translation } == listOf("官方第一句翻译", null, "官方第二遍副歌"))
}

private fun checkJmxClientAndResolver() {
    val server = MBeanServerFactory.newMBeanServer()
    val name = ObjectName("dev.gaboron.spw:type=Lyrics,version=1")
    val absentClient = CurrentLyricsClient(server, name)
    check(!absentClient.isAvailable() && absentClient.read() == null)

    val fake = FakeCurrentLyrics()
    server.registerMBean(StandardMBean(fake, FakeCurrentLyricsMBean::class.java), name)
    val client = CurrentLyricsClient(server, name)
    check(client.isAvailable())

    val track = AuthoritativeTrackIdentity.host("t-1", "C:\\Music\\a.flac", "Song A", "Singer", 120_000L)
    fake.snapshot.set(encodeSnapshot(
        sessionId = "session-1",
        revision = 1L,
        trackRevision = 1L,
        trackKey = "key-a",
        track = track,
        status = "ready",
        updating = false,
        offsetMs = 500L,
        lines = listOf(
            AuthoritativeLyricLine(0, 2000, "안녕", "你好", "安宁"),
            AuthoritativeLyricLine(2000, 4000, "사랑해", "", "撒浪黑"),
        ),
    ))
    val decoded = client.read()
    check(decoded != null && decoded.lines.size == 2)
    check(decoded.lines[0].translation == "你好" && decoded.lines[0].romanization == "安宁")
    check(decoded.lines[1].translation == "" && decoded.lines[1].romanization == "撒浪黑")

    // Inactive endpoint returns null.
    fake.active.set(false)
    check(client.read() == null)
    fake.active.set(true)

    // Session mismatch is rejected.
    fake.sessionId.set("session-2")
    check(client.read() == null)
    fake.sessionId.set("session-1")

    // Absent MBean triggers zero retries in resolver.
    val absentTimeline = PlaybackTimeline { 0L }
    absentTimeline.trackChanged(Track("Song A", "Singer", "C:\\Music\\a.flac"))
    val absentUpdate = checkNotNull(absentTimeline.lyricsChanged(listOf(
        row(500, 2500, "별빛이 내려오면 함께", "别比伊  内料偶棉  汉给\n星光降临时我们在一起"),
        row(2500, 4500, "조용히 너를 불러본다", "左永黑  诺而  不罗本达\n悄悄呼唤着你的名字"),
    )))
    val absentServer = MBeanServerFactory.newMBeanServer()
    val absentResolver = LyricsTranslationResolver(absentTimeline, CurrentLyricsClient(absentServer, name))
    try {
        absentResolver.resolve(absentUpdate) { track }
        Thread.sleep(100)
        check(absentTimeline.snapshot().lyrics.map { it.translation } == listOf(
            "星光降临时我们在一起",
            "悄悄呼唤着你的名字",
        ))
    } finally {
        absentResolver.close()
    }

    // Active MBean resolves asynchronously and corrects both rows.
    val timeline = PlaybackTimeline { 0L }
    timeline.stateChanged(PlaybackStatus.READY)
    timeline.trackChanged(Track("Song A", "Singer", "C:\\Music\\a.flac"))
    val rawLines = listOf(
        row(500, 2500, "안녕", "安宁"),
        row(2500, 4500, "사랑해", "撒浪黑"),
    )
    val update = checkNotNull(timeline.lyricsChanged(rawLines))
    val resolver = LyricsTranslationResolver(timeline, client)
    try {
        resolver.resolve(update) { track }
        awaitCondition {
            val lyrics = timeline.snapshot().lyrics
            lyrics.size == 2 && lyrics[0].translation == "你好" && lyrics[1].translation == null
        }
        // Subsequent single-line callback carrying original pureSubText MUST NOT overwrite resolved translation!
        timeline.lineChanged(rawLines[1])
        check(timeline.snapshot().line?.translation == null) {
            "Single-line callback overwrote resolved null translation: ${timeline.snapshot().line?.translation}"
        }
        timeline.lineChanged(rawLines[0].copy(translation = "安宁"))
        check(timeline.snapshot().line?.translation == "你好") {
            "Single-line callback overwrote resolved translation: ${timeline.snapshot().line?.translation}"
        }
        check(timeline.snapshot().translationsResolved)
    } finally {
        resolver.close()
    }

    // Wrong protocol version is ignored.
    val wrongProtoServer = MBeanServerFactory.newMBeanServer()
    wrongProtoServer.registerMBean(
        StandardMBean(FakeCurrentLyrics(protocolVersion = 2), FakeCurrentLyricsMBean::class.java),
        name,
    )
    check(CurrentLyricsClient(wrongProtoServer, name).read() == null)
}

private fun checkTimelineRacesAndLowPerformance() {
    val timeline = PlaybackTimeline { 0L }
    timeline.stateChanged(PlaybackStatus.READY)
    val trackA = Track("Song A", "Singer", "C:\\Music\\a.flac")
    val trackB = Track("Song B", "Singer", "C:\\Music\\b.flac")

    // 1. Track switch A -> B -> A discards stale result from first A.
    timeline.trackChanged(trackA)
    val updateA1 = checkNotNull(timeline.lyricsChanged(listOf(row(0, 2000, "line", "旧翻译"))))
    timeline.trackChanged(trackB)
    checkNotNull(timeline.lyricsChanged(listOf(row(0, 2000, "other", "B翻译"))))
    timeline.trackChanged(trackA)
    val updateA2 = checkNotNull(timeline.lyricsChanged(listOf(row(0, 2000, "line", "新A翻译"))))
    check(!timeline.applyResolvedLyrics(updateA1.trackGeneration, updateA1.documentVersion,
        listOf(row(0, 2000, "line", "过期A1"))))
    check(timeline.snapshot().lyrics.first().translation == "新A翻译")
    check(timeline.applyResolvedLyrics(updateA2.trackGeneration, updateA2.documentVersion,
        listOf(row(0, 2000, "line", "权威A2"))))
    check(timeline.snapshot().lyrics.first().translation == "权威A2")

    // 2. Document replacement (rematch / delay adjustment) discards stale document version.
    val updateDoc2 = checkNotNull(timeline.lyricsChanged(listOf(row(500, 2500, "line", "重搜后"))))
    check(!timeline.applyResolvedLyrics(updateA2.trackGeneration, updateA2.documentVersion,
        listOf(row(0, 2000, "line", "过期文档"))))
    check(timeline.snapshot().lyrics.first().startMs == 500L)
    check(timeline.applyResolvedLyrics(updateDoc2.trackGeneration, updateDoc2.documentVersion,
        listOf(row(500, 2500, "line", "重搜权威"))))
    check(timeline.snapshot().lyrics.first().translation == "重搜权威")

    // 3. Preserves active overlapping line via canonical key when translation updates.
    val lead = row(1000, 5000, "lead", "raw lead")
    val duet = row(1000, 6000, "duet", "raw duet")
    val overlapUpdate = checkNotNull(timeline.lyricsChanged(listOf(lead, duet)))
    timeline.positionChanged(1500)
    timeline.lineChanged(duet)
    check(timeline.snapshot().line?.text == "duet")
    check(timeline.applyResolvedLyrics(overlapUpdate.trackGeneration, overlapUpdate.documentVersion,
        listOf(lead.copy(translation = "lead译"), duet.copy(translation = "duet译"))))
    check(timeline.snapshot().line?.text == "duet" && timeline.snapshot().line?.translation == "duet译")

    // 4. Low performance profile reduces optional retries (1 retry vs 3) while still reading once.
    check(PerformanceProfile.LOW.lyricsApiMaxRetries < PerformanceProfile.STANDARD.lyricsApiMaxRetries)
    check(PerformanceProfile.LOW.lyricsApiMaxRetries >= 1)
    checkRetryCount(PerformanceProfile.STANDARD, expectedMinReads = 4, expectedMaxReads = 4)
    checkRetryCount(PerformanceProfile.LOW, expectedMinReads = 2, expectedMaxReads = 2)

    // 5. Async resolver transitioning from loading -> ready succeeds in LOW mode too.
    val server = MBeanServerFactory.newMBeanServer()
    val name = ObjectName("dev.gaboron.spw:type=Lyrics,version=1")
    val track = AuthoritativeTrackIdentity.host("id-low", "C:\\Music\\low.flac", "Low", "Artist", 60_000L)
    val fake = FakeCurrentLyrics(snapshot = AtomicReference(encodeSnapshot(
        "session-1", 1L, 1L, "k-low", track, "loading", updating = true, offsetMs = 0L, lines = emptyList(),
    )))
    server.registerMBean(StandardMBean(fake, FakeCurrentLyricsMBean::class.java), name)
    val lowTimeline = PlaybackTimeline { 0L }
    lowTimeline.stateChanged(PlaybackStatus.READY)
    lowTimeline.trackChanged(Track("Low", "Artist", "C:\\Music\\low.flac"))
    val lowUpdate = checkNotNull(lowTimeline.lyricsChanged(listOf(row(0, 2000, "안녕", "安宁"))))
    val lowResolver = LyricsTranslationResolver(
        lowTimeline,
        CurrentLyricsClient(server, name),
        performance = { PerformanceProfile.LOW },
    )
    val readyOnce = Executors.newSingleThreadScheduledExecutor()
    try {
        readyOnce.schedule({
            fake.snapshot.set(encodeSnapshot(
                "session-1", 2L, 1L, "k-low", track, "ready", updating = false, offsetMs = 0L,
                lines = listOf(AuthoritativeLyricLine(0, 2000, "안녕", "你好", "安宁")),
            ))
        }, 150, TimeUnit.MILLISECONDS)
        lowResolver.resolve(lowUpdate) { track }
        awaitCondition(timeoutMs = 3_000L) {
            lowTimeline.snapshot().lyrics.firstOrNull()?.translation == "你好"
        }
    } finally {
        lowResolver.close()
        readyOnce.shutdownNow()
    }
}

private fun checkRetryCount(profile: PerformanceProfile, expectedMinReads: Int, expectedMaxReads: Int) {
    val server = MBeanServerFactory.newMBeanServer()
    val name = ObjectName("dev.gaboron.spw:type=Lyrics,version=1")
    val track = AuthoritativeTrackIdentity.host("id-r", "C:\\Music\\retry.flac", "Retry", "Artist", 60_000L)
    val fake = FakeCurrentLyrics(snapshot = AtomicReference(encodeSnapshot(
        "session-1", 1L, 1L, "k-r", track, "loading", updating = true, offsetMs = 0L, lines = emptyList(),
    )))
    server.registerMBean(StandardMBean(fake, FakeCurrentLyricsMBean::class.java), name)
    val timeline = PlaybackTimeline { 0L }
    timeline.stateChanged(PlaybackStatus.READY)
    timeline.trackChanged(Track("Retry", "Artist", "C:\\Music\\retry.flac"))
    val update = checkNotNull(timeline.lyricsChanged(listOf(row(0, 2000, "line", "raw"))))
    val fastProfile = if (profile == PerformanceProfile.LOW) PerformanceProfile.LOW else PerformanceProfile.STANDARD
    val resolver = LyricsTranslationResolver(
        timeline,
        CurrentLyricsClient(server, name),
        performance = { fastProfile },
    )
    try {
        resolver.resolve(update) { track }
        val waitMs = fastProfile.lyricsApiRetryDelayMs * (fastProfile.lyricsApiMaxRetries + 1) + 500L
        Thread.sleep(waitMs)
        val reads = fake.snapshotReads.get()
        check(reads in expectedMinReads..expectedMaxReads) {
            "Expected $expectedMinReads..$expectedMaxReads reads for $profile, got $reads"
        }
    } finally {
        resolver.close()
    }
}

private fun awaitCondition(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (System.nanoTime() < deadline) {
        if (predicate()) return
        CountDownLatch(1).await(20, TimeUnit.MILLISECONDS)
    }
    check(predicate()) { "Timed out waiting for condition after ${timeoutMs}ms" }
}

private fun encodeSnapshot(
    sessionId: String,
    revision: Long,
    trackRevision: Long,
    trackKey: String,
    track: AuthoritativeTrackIdentity,
    status: String,
    updating: Boolean,
    offsetMs: Long,
    lines: List<AuthoritativeLyricLine>,
): CompositeData {
    val lineKeys = arrayOf("startMs", "endMs", "text", "translation", "romanization", "background", "agent")
    val lineTypes = arrayOf<OpenType<*>>(
        SimpleType.LONG, SimpleType.LONG, SimpleType.STRING, SimpleType.STRING,
        SimpleType.STRING, SimpleType.BOOLEAN, SimpleType.STRING,
    )
    val lineType = CompositeType("CurrentLyricsLine", "CurrentLyricsLine", lineKeys, lineKeys, lineTypes)
    val linesType = ArrayType<CompositeData>(1, lineType)
    val encodedLines = Array<CompositeData>(lines.size) { index ->
        val line = lines[index]
        CompositeDataSupport(
            lineType,
            linkedMapOf<String, Any>(
                "startMs" to line.startMs,
                "endMs" to line.endMs,
                "text" to line.text,
                "translation" to line.translation,
                "romanization" to line.romanization,
                "background" to line.background,
                "agent" to line.agent,
            ),
        )
    }
    val fields = linkedMapOf<String, Any>(
        "sessionId" to sessionId,
        "revision" to revision,
        "trackRevision" to trackRevision,
        "trackKey" to trackKey,
        "trackId" to track.trackId,
        "path" to track.path,
        "title" to track.title,
        "artist" to track.artist,
        "album" to "",
        "durationMs" to track.durationMs,
        "playbackProvider" to track.playbackProvider,
        "playbackUri" to track.playbackUri,
        "playbackSessionId" to track.playbackSessionId,
        "playbackTrackRevision" to track.playbackTrackRevision,
        "playbackObjectName" to track.playbackObjectName,
        "origin" to if (track.isExternal) "external" else "plugin",
        "source" to "KUGOU",
        "sourceName" to "KuGou",
        "format" to "lrc",
        "ttml" to "",
        "spl" to "",
        "lines" to encodedLines,
        "offsetMs" to offsetMs,
        "trackOffsetMs" to offsetMs,
        "sourceOffsetMs" to 0L,
        "status" to status,
        "updating" to updating,
        "updatedAtNanos" to System.nanoTime(),
    )
    val keys = fields.keys.toTypedArray()
    val types = fields.values.map { value ->
        when (value) {
            is String -> SimpleType.STRING
            is Boolean -> SimpleType.BOOLEAN
            is Array<*> -> linesType
            else -> SimpleType.LONG
        } as OpenType<*>
    }.toTypedArray()
    return CompositeDataSupport(
        CompositeType("CurrentLyricsSnapshot", "CurrentLyricsSnapshot", keys, keys, types),
        fields,
    )
}
