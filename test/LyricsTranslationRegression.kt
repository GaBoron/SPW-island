// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.core

import io.github.gaboron.spwisland.host.CurrentLyricsClient
import io.github.gaboron.spwisland.host.CurrentLyricsDocument
import io.github.gaboron.spwisland.host.CurrentLyricsResolver
import io.github.gaboron.spwisland.host.ExternalLyrics
import java.util.concurrent.CountDownLatch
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
    var afterRead: (() -> Unit)? = null,
) : FakeCurrentLyricsMBean {
    override fun getProtocolVersion(): Int = protocolVersion
    override fun getActive(): Boolean = active.get()
    override fun getSessionId(): String = sessionId.get()
    override fun getSnapshot(): CompositeData? {
        snapshotReads.incrementAndGet()
        return snapshot.get().also { afterRead?.invoke() }
    }
}

internal fun checkLyricsTranslation() {
    checkTtmlLanguages()
    checkTtmlBackgroundLyrics()
    checkFallbackClassification()
    checkMatcherContracts()
    checkJmxClientAndResolver()
    println("Lyrics translation API, fallback, external identity, race and low-performance checks passed")
}

private fun checkTtmlBackgroundLyrics() {
    val ttmlWithBg = """<?xml version="1.0" encoding="UTF-8"?>
        <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
        <body><div>
          <p begin="37.511" end="39.555">
            <span begin="37.511" end="37.815">It's</span> <span begin="37.815" end="39.555">in my veins</span>
            <span ttm:role="x-translation" xml:lang="zh-CN">早已融进我的血液</span>
            <span ttm:role="x-bg"><span begin="39.475" end="39.631">(Hel</span><span begin="39.631" end="39.965">lo)</span><span ttm:role="x-translation" xml:lang="zh-CN">嗨</span></span>
          </p>
          <p begin="56.895" dur="1.789s">
            Oh, just to go
            <span ttm:role="x-translation" xml:lang="zh-CN">哦，才能出门</span>
            <span ttm:role="x-bg">(To go)<span ttm:role="x-translation" xml:lang="zh-CN">才能出门</span></span>
          </p>
        </div></body></tt>"""
    val hostOnlyMain = listOf(
        row(37_511, 39_555, "It's in my veins", "早已融进我的血液"),
        row(56_895, 58_684, "Oh, just to go", "哦，才能出门"),
    )

    // 1. Local TTML fallback upgrades host lyrics when host stripped x-bg, including dur and inherited bg timing.
    val upgraded = checkNotNull(CurrentLyricsDocument.fromLocalTtml(hostOnlyMain, ttmlWithBg))
    check(upgraded.lines.size == 4) { "Expected 2 main + 2 bg lines, got ${upgraded.lines}" }
    val bgWordTimed = upgraded.lines.single { it.text == "(Hello)" }
    check(bgWordTimed.startMs == 39_475L && bgWordTimed.endMs == 39_965L && bgWordTimed.translation == "嗨")
    check(bgWordTimed.timedWords == listOf(Word(39_475, 39_631, "(Hel"), Word(39_631, 39_965, "lo)")))
    val bgInherited = upgraded.lines.single { it.text == "(To go)" }
    check(bgInherited.startMs == 56_895L && bgInherited.endMs == 58_684L && bgInherited.translation == "才能出门")

    // 2. Multi-line shows both overlapping main and background vocals; single-line stays strictly single-line.
    val selector = ActiveLyrics()
    val snap = PlaybackSnapshot(Track("1% Battery Girl", "ChiliChill", ""), upgraded.lastStarted(39_500),
        39_500, true, PlaybackStatus.READY, lyrics = upgraded.lines, translationsResolved = true)
    check(selector.select(snap, true).map { it.text } == listOf("It's in my veins", "(Hello)"))
    check(selector.select(snap, false).size == 1)

    // 3. Mismatched local TTML or TTML without background vocals must not override host lyrics.
    val mismatchedHost = listOf(row(1_000, 3_000, "Completely different song"))
    check(CurrentLyricsDocument.fromLocalTtml(mismatchedHost, ttmlWithBg) == null)
    val noBgTtml = """<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="37.511" end="39.555">It's in my veins</p></div></body></tt>"""
    check(CurrentLyricsDocument.fromLocalTtml(hostOnlyMain, noBgTtml) == null)

    // 4. External TTML preserves background lines omitted from SPL.
    val externalSplOnlyMain = ExternalLyrics(
        format = "ttml",
        content = ttmlWithBg,
        spl = "[00:37.511]It's in my veins[00:39.555]\n[00:56.895]Oh, just to go[00:58.684]",
        offsetMs = 100,
        revision = 1,
    )
    val externalLines = CurrentLyricsDocument.external(externalSplOnlyMain, 120_000)
    check(externalLines.any { it.text == "(Hello)" && it.startMs == 39_575L && it.translation == "嗨" }) { externalLines }
    check(externalLines.any { it.text == "(To go)" && it.startMs == 56_995L && it.translation == "才能出门" }) { externalLines }

    // 5. Resolver applies local TTML fallback when JMX is absent/following_host and yields to JMX ready/empty.
    val server = MBeanServerFactory.newMBeanServer()
    val name = ObjectName("dev.gaboron.spw:type=Lyrics,version=1")
    val fake = FakeCurrentLyrics()
    server.registerMBean(StandardMBean(fake, FakeCurrentLyricsMBean::class.java), name)
    val client = CurrentLyricsClient(server, name)
    val track = AuthoritativeTrackIdentity.host("t-bg", "C:\\Music\\1% Battery Girl.flac", "1% Battery Girl", "ChiliChill", 206_729L)
    val timeline = PlaybackTimeline { 0L }
    timeline.stateChanged(PlaybackStatus.READY)
    timeline.trackChanged(Track(track.title, track.artist, track.path), track.trackId)
    val localReads = AtomicInteger(0)
    val resolver = CurrentLyricsResolver({ timeline.lyricsTarget() }, client, localTtml = {
        localReads.incrementAndGet()
        listOf(ttmlWithBg)
    })
    try {
        // JMX has no snapshot (e.g. SPW skipped onBeforeLoadLyrics); host delivers main-only lines.
        timeline.lyricsChanged(hostOnlyMain)
        resolver.refresh()
        check(timeline.snapshot().lyrics.size == 4 && localReads.get() == 1)
        // Subsequent polls reuse the cached local TTML without re-reading disk.
        resolver.refresh()
        check(localReads.get() == 1)
        // JMX following_host also keeps local TTML background lines.
        fake.snapshot.set(encodeSnapshot("session-1", 1L, 1L, "k-bg", track, "following_host", false, 0L, emptyList()))
        resolver.refresh()
        check(timeline.snapshot().lyrics.size == 4)
        // Once JMX publishes ready, JMX takes precedence immediately.
        fake.snapshot.set(encodeSnapshot("session-1", 2L, 1L, "k-bg", track, "ready", false, 0L,
            listOf(AuthoritativeLyricLine(1000, 2000, "from-jmx", "", ""))))
        resolver.refresh()
        check(timeline.snapshot().lyrics.map { it.text } == listOf("from-jmx"))
        // JMX empty also suppresses local fallback.
        fake.snapshot.set(encodeSnapshot("session-1", 3L, 1L, "k-bg", track, "empty", false, 0L, emptyList()))
        resolver.refresh()
        check(timeline.snapshot().lyrics.isEmpty())
    } finally {
        resolver.close()
    }
}

private fun checkTtmlLanguages() {
    val xml = """<tt xmlns:ttm="http://www.w3.org/ns/ttml#metadata"
        xmlns:i="http://music.apple.com/lyric-ttml-internal" xml:lang="ja">
        <head><metadata><i:translations>
          <i:translation xml:lang="zh-TW"><i:text for="a">雲</i:text></i:translation>
          <i:translation xml:lang="zh-CN"><i:text for="a">云</i:text></i:translation>
        </i:translations></metadata></head>
        <body><div>
          <p begin="1s" end="2s"><span begin="1s" end="2s">wind</span><span ttm:role="x-translation" xml:lang="zh-Hans">风</span><span ttm:role="x-translation" xml:lang="zh-Hant">風</span></p>
          <p begin="2s" end="3s" i:key="a">cloud</p>
          <p begin="3s" end="4s">rain<span role="translation" xml:lang="en">rainfall</span></p>
          <p begin="4s" end="5s">snow<span role="x-translation">雪</span></p>
        </div></body></tt>"""
    val rows = listOf("wind", "cloud", "rain", "snow").mapIndexed { i, text ->
        AuthoritativeLyricLine((i + 1) * 1000L, (i + 2) * 1000L, text, listOf("风\n風", "雲\n云", "rainfall", "雪")[i], "")
    }
    val snapshot = AuthoritativeLyricsSnapshot("s", 1, 1, "k", AuthoritativeTrackIdentity(),
        "ready", false, 0, rows, xml, format = "ttml")
    for (input in listOf(snapshot, snapshot.copy(lines = emptyList()))) {
        val lines = checkNotNull(CurrentLyricsDocument.read(input, 5000)).lines
        check(lines.map { it.translation } == listOf("风", "云", null, "雪")) { lines }
        check(lines.map { it.text } == rows.map { it.text } && lines.first().words.single().text == "wind")
    }
    val external = ExternalLyrics("ttml", xml, "[00:02]cloud\n[00:02]雲\n[00:02]云", 200, 1)
    val line = CurrentLyricsDocument.external(external, 5000).single()
    check(line.translation == "云" && line.startMs == 2200L)
    val untimed = snapshot.copy(ttml = "", lines = listOf(rows.first().copy(startMs = -1, translation = "wind\n风")))
    check(CurrentLyricsDocument.read(untimed, 5000)?.lines?.single()?.translation == "风")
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
    check(LyricsTrackMatcher.matchesTrack(hostTrack, snapshotTrack))
    check(!LyricsTrackMatcher.matchesTrack(hostTrack, snapshotTrack.copy(path = "C:/Music/other.flac")))
    check(!LyricsTrackMatcher.matchesTrack(hostTrack, snapshotTrack.copy(trackId = "id-2")))
    check(!LyricsTrackMatcher.matchesTrack(hostTrack, snapshotTrack.copy(title = "Other")))
    check(!LyricsTrackMatcher.matchesTrack(hostTrack, snapshotTrack.copy(durationMs = 200_000L)))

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
    check(!LyricsTrackMatcher.matchesTrack(hostTrack, externalTrack))
    check(!LyricsTrackMatcher.matchesTrack(externalTrack, hostTrack))
    check(LyricsTrackMatcher.matchesTrack(externalTrack, externalTrack.copy()))
    check(!LyricsTrackMatcher.matchesTrack(externalTrack, externalTrack.copy(playbackTrackRevision = 5L)))
    check(!LyricsTrackMatcher.matchesTrack(externalTrack, externalTrack.copy(playbackSessionId = "ext-session-2")))
    check(!LyricsTrackMatcher.matchesTrack(externalTrack, externalTrack.copy(playbackUri = "spotify:track:def")))
    check(!LyricsTrackMatcher.matchesTrack(externalTrack, externalTrack.copy(playbackObjectName = "other")))

    check(PerformanceProfile.LOW.lyricsApiIntervalMs > PerformanceProfile.STANDARD.lyricsApiIntervalMs)
}

private fun checkJmxClientAndResolver() {
    val server = MBeanServerFactory.newMBeanServer()
    val name = ObjectName("dev.gaboron.spw:type=Lyrics,version=1")
    val absentClient = CurrentLyricsClient(server, name)
    check(absentClient.read() == null)

    val fake = FakeCurrentLyrics()
    server.registerMBean(StandardMBean(fake, FakeCurrentLyricsMBean::class.java), name)
    val client = CurrentLyricsClient(server, name)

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

    val timeline = PlaybackTimeline { 0L }
    timeline.stateChanged(PlaybackStatus.READY)
    val song = Track(track.title, track.artist, track.path)
    val token = timeline.trackChanged(song, track.trackId)
    val resolver = CurrentLyricsResolver({ timeline.lyricsTarget() }, client)
    val rows = listOf(
        AuthoritativeLyricLine(1000, 3000, "one two", "一二", "音译"),
        AuthoritativeLyricLine(1000, 3500, "echo", "", "空耳", background = true),
        AuthoritativeLyricLine(4000, 6000, "one two", "重复", ""),
    )
    val xml = """<tt xmlns:ttm="http://www.w3.org/ns/ttml#metadata"><body><div>
        <p begin="00:01.000" end="00:03.000"><span begin="1s" end="1.2s">one</span>
        <span begin="1500ms" end="2.7s">two</span><span ttm:role="x-roman">音译</span></p>
        </div></body></tt>"""
    val spl = """[00:01.000]one two[00:03.000]
        |[00:01.000]音译
        |[00:01.001]<00:01.001>ec<00:01.200><00:01.300>ho[00:03.500]
        |[00:04.000]<00:04.000>one <00:05.000>two[00:06.000]""".trimMargin()
    fun publish(revision: Long, status: String = "ready", delay: Long = 500,
                identity: AuthoritativeTrackIdentity = track, body: String = xml) {
        fake.snapshot.set(encodeSnapshot(fake.sessionId.get(), revision, 1L, "key-a", identity,
            status, true, delay, rows, body, spl))
        resolver.refresh()
    }
    try {
        // No document or line callback. The clock drives both normal playback and paused seeks.
        timeline.positionChanged(1600)
        publish(2)
        val first = timeline.snapshot()
        check(first.usesWordTiming && first.translationsResolved)
        check(first.lyrics.map { it.translation } == listOf("一二", null, "重复"))
        check(first.lyrics.map { it.startMs } == listOf(1500L, 1500L, 4500L))
        check(first.lyrics[0].timedWords == listOf(Word(1500, 1700, "one "), Word(2000, 3200, "two")))
        check(first.lyrics[1].timedWords == listOf(Word(1501, 1700, "ec"), Word(1800, 4000, "ho")))
        check(first.lyrics[2].timedWords.last() == Word(5500, 6500, "two"))
        val cached = client.read()
        check(client.read() === cached)
        val reads = fake.snapshotReads.get()
        repeat(100) { timeline.snapshot() }
        check(fake.snapshotReads.get() == reads)
        timeline.seek(4700)
        check(timeline.snapshot().line?.translation == "重复")
        val host = row(0, 6000, "host")
        timeline.lyricsChanged(listOf(host))
        timeline.lineChanged(host)
        resolver.refresh()
        check(timeline.snapshot().lyrics === first.lyrics)
        publish(3, delay = -1100)
        check(timeline.snapshot().lyrics.first().timedWords.first() == Word(0, 100, "one "))
        publish(4, "empty")
        timeline.lyricsChanged(listOf(host))
        check(timeline.snapshot().lyrics.isEmpty() && timeline.snapshot().line == null)
        publish(5, "following_host")
        check(timeline.snapshot().lyrics == listOf(host))
        publish(6, "loading")
        check(timeline.snapshot().lyrics.isEmpty())
        publish(7, body = "<broken")
        check(timeline.snapshot().lyrics.last().timedWords.size == 2)
        fake.active.set(false)
        resolver.refresh()
        check(timeline.snapshot().lyrics == listOf(host))
        fake.active.set(true)
        fake.sessionId.set("restarted")
        publish(7, delay = 0)
        check(timeline.snapshot().lyrics.first().startMs == 1000L)
        publish(8, identity = track.copy(trackId = "other"))
        check(timeline.snapshot().lyrics == listOf(host))
        fake.afterRead = {
            fake.afterRead = null
            fake.snapshot.set(encodeSnapshot("restarted", 10, 1, "key-a", track, "empty", false, 0, emptyList()))
        }
        publish(9)
        check(timeline.snapshot().lyrics == listOf(host))
        resolver.refresh()
        check(timeline.snapshot().lyrics.isEmpty())
        publish(11)
        timeline.stateChanged(PlaybackStatus.ENDED)
        check(timeline.snapshot().lyrics.isEmpty())
        timeline.stateChanged(PlaybackStatus.READY)
        resolver.refresh()
        check(timeline.snapshot().lyrics == first.lyrics)
        timeline.trackChanged(Track("Other", "", "other"))
        timeline.trackChanged(song, track.trackId)
        timeline.applyApiLyrics(token, LyricsDocument.EMPTY.withUpdates(first.lyrics))
        check(timeline.snapshot().lyrics.isEmpty())

        // The scheduled reader keeps following changes without further SPW callbacks.
        fake.snapshot.set(null)
        resolver.start()
        val before = fake.snapshotReads.get()
        awaitCondition { fake.snapshotReads.get() > before }
        fake.snapshot.set(encodeSnapshot("restarted", 10, 2, "new-a", track, "ready", false, 0,
            listOf(AuthoritativeLyricLine(-1, -1, "plain", "", "空耳")), spl = "plain\n空耳"))
        awaitCondition { timeline.snapshot().line?.text == "plain" }
        check(timeline.snapshot().line?.translation == null)
        server.unregisterMBean(name)
        awaitCondition { timeline.snapshot().lyrics.isEmpty() }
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
    ttml: String = "",
    spl: String = "",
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
        "ttml" to ttml,
        "spl" to spl,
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
