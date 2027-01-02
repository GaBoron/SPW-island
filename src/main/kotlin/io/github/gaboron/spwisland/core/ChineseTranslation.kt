// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.core

/** Selects display text from merged, untagged secondary lyric lines when authoritative API metadata is unavailable. */
internal object ChineseTranslation {
    private val whitespaceRuns = Regex("""[ \u3000\t]+""")
    private val multiSpaceGap = Regex("""\S[ \u3000]{2,}\S""")
    private val latinWord = Regex("""[A-Za-z]+(?:'[A-Za-z]+)?""")

    // Conservative thresholds calibrated so occasional double spaces or English words in real
    // Chinese translations never cause false suppression.
    private const val DOC_SLOT_MARGIN = 1.0
    private const val DOC_SLOT_ROMAN_MIN = 1.5
    private const val LINE_MARGIN = 1.5
    private const val LINE_ROMAN_MIN = 2.0
    private const val SINGLE_DOC_AVG_MIN = 2.0
    private const val SINGLE_ROW_EXTREME_MIN = 4.5
    private const val MIXED_DOC_SINGLE_ROMAN_MIN = 2.5

    fun select(source: String?): String? {
        val candidates = chineseCandidates(secondaryLines(source))
        if (candidates.size <= 1) return candidates.firstOrNull()
        val scored = candidates.map { it to scoreRomanization(EMPTY_MAIN, it).score }
        val lowest = scored.minBy { it.second }
        val highest = scored.maxBy { it.second }
        return if (highest.second >= LINE_ROMAN_MIN && highest.second - lowest.second >= LINE_MARGIN) {
            lowest.first
        } else {
            candidates.first()
        }
    }

    /**
     * Classifies a complete lyric document using cross-line slot consistency, Hangul syllable/group
     * alignment, spacing, and verbatim Latin/Han mixing. Falls back to source order or retains the
     * line whenever evidence is insufficient.
     */
    fun classifyDocument(lines: List<LyricLine>): List<LyricLine> {
        if (lines.isEmpty()) return lines
        val rows = lines.map { line ->
            val candidates = chineseCandidates(secondaryLines(line.translation))
            val evidence = if (candidates.isEmpty()) emptyList() else {
                val main = analyzeMain(line.text)
                candidates.map { scoreRomanization(main, it) }
            }
            RowAnalysis(line, candidates, evidence)
        }

        // Group rows with the same candidate count (>= 2) to learn which secondary slot holds
        // romanization independent of source order (translation-first or romanization-first).
        val preferredSlotByCount = mutableMapOf<Int, Int>()
        rows.filter { it.candidates.size >= 2 }
            .groupBy { it.candidates.size }
            .forEach { (count, group) ->
                val averages = List(count) { slot ->
                    group.sumOf { it.evidence[slot].score } / group.size
                }
                val ranked = averages.withIndex().sortedBy { it.value }
                val best = ranked[0]
                val runnerUp = ranked[1]
                if (runnerUp.value >= DOC_SLOT_ROMAN_MIN && runnerUp.value - best.value >= DOC_SLOT_MARGIN) {
                    preferredSlotByCount[count] = best.index
                }
            }

        val hasLearnedMultiSlot = preferredSlotByCount.isNotEmpty()
        val singleHangulRows = rows.filter { it.candidates.size == 1 && it.evidence[0].isHangulMain }
        val suppressSingleHangulDoc = shouldSuppressSingleCandidateDocument(singleHangulRows)

        return rows.map { row ->
            val resolved = when (row.candidates.size) {
                0 -> null
                1 -> {
                    val evidence = row.evidence[0]
                    val suppress = when {
                        evidence.isHangulMain && suppressSingleHangulDoc -> true
                        hasLearnedMultiSlot && evidence.score >= MIXED_DOC_SINGLE_ROMAN_MIN &&
                            evidence.hasStrongSignal -> true
                        else -> false
                    }
                    if (suppress) null else row.candidates[0]
                }
                else -> {
                    val docSlot = preferredSlotByCount[row.candidates.size]
                    if (docSlot != null) {
                        row.candidates[docSlot]
                    } else {
                        val lowest = row.evidence.withIndex().minBy { it.value.score }
                        val highest = row.evidence.withIndex().maxBy { it.value.score }
                        if (highest.value.score >= LINE_ROMAN_MIN &&
                            highest.value.score - lowest.value.score >= LINE_MARGIN
                        ) {
                            row.candidates[lowest.index]
                        } else {
                            row.candidates.first()
                        }
                    }
                }
            }
            if (resolved == row.line.translation) row.line else row.line.copy(translation = resolved)
        }
    }

    private fun shouldSuppressSingleCandidateDocument(rows: List<RowAnalysis>): Boolean {
        if (rows.isEmpty()) return false
        if (rows.size == 1) {
            val evidence = rows[0].evidence[0]
            return evidence.score >= SINGLE_ROW_EXTREME_MIN &&
                evidence.hasMultiSpace &&
                evidence.exactGroupCountMatch
        }
        val suspicious = rows.count { it.evidence[0].score >= LINE_ROMAN_MIN }
        val strong = rows.count { it.evidence[0].hasStrongSignal }
        val avgScore = rows.sumOf { it.evidence[0].score } / rows.size
        return strong >= 2 && suspicious * 2 >= rows.size && avgScore >= SINGLE_DOC_AVG_MIN
    }

    private fun secondaryLines(source: String?): List<String> =
        source?.lineSequence()?.map(String::trim)?.filter(String::isNotBlank)
            ?.distinct()?.toList().orEmpty()

    private fun chineseCandidates(lines: List<String>): List<String> =
        lines.filter(::isChineseCandidate)

    private fun isChineseCandidate(text: String): Boolean {
        var hasHan = false
        var offset = 0
        while (offset < text.length) {
            val point = text.codePointAt(offset)
            when (Character.UnicodeScript.of(point)) {
                Character.UnicodeScript.HAN -> hasHan = true
                Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
                Character.UnicodeScript.HANGUL -> return false
                else -> Unit
            }
            offset += Character.charCount(point)
        }
        return hasHan
    }

    private data class RomanizationEvidence(
        val score: Double,
        val isHangulMain: Boolean,
        val hasMultiSpace: Boolean,
        val exactGroupCountMatch: Boolean,
        val hasStrongSignal: Boolean,
    )

    private class MainAnalysis(
        val text: String,
        val counts: ScriptCounts,
        val groups: List<MeaningfulGroup>,
    ) {
        val isHangulMain: Boolean = counts.hangul >= 2 && counts.hangul >= counts.han
        val latinTokens: Set<String> by lazy(LazyThreadSafetyMode.NONE) {
            if (counts.latin == 0) emptySet()
            else latinWord.findAll(text).mapTo(HashSet()) { it.value.lowercase() }
        }
    }

    private val EMPTY_MAIN = MainAnalysis("", ScriptCounts(0, 0, 0, 0), emptyList())

    private fun analyzeMain(main: String): MainAnalysis {
        if (main.isEmpty()) return EMPTY_MAIN
        val counts = scriptCounts(main)
        val groups = if (counts.hangul >= 2 && counts.hangul >= counts.han) splitMeaningfulGroups(main) else emptyList()
        return MainAnalysis(main, counts, groups)
    }

    private fun scoreRomanization(main: MainAnalysis, candidate: String): RomanizationEvidence {
        val mainCounts = main.counts
        val subCounts = scriptCounts(candidate)
        val isHangulMain = main.isHangulMain

        val multiSpaceCount = multiSpaceGap.findAll(candidate).count()
        val hasMultiSpace = multiSpaceCount > 0

        val mainGroups = main.groups
        val subGroups = splitMeaningfulGroups(candidate)

        var subHanOnlyCount = 0
        var subHanOnlyTotalLen = 0
        var shortHanCount = 0
        var singleHanCount = 0
        for (group in subGroups) {
            val c = group.counts
            if (c.han > 0 && c.latin == 0 && c.hangul == 0 && c.kana == 0) {
                subHanOnlyCount++
                subHanOnlyTotalLen += c.han
                if (c.han <= 2) shortHanCount++
                if (c.han == 1) singleHanCount++
            }
        }
        val avgHanGroupLen = if (subHanOnlyCount == 0) 0.0 else subHanOnlyTotalLen.toDouble() / subHanOnlyCount
        val shortHanRatio = if (subHanOnlyCount == 0) 0.0 else shortHanCount.toDouble() / subHanOnlyCount

        var hasMixedLatinHan = false
        var mirroredLatin = false
        if (subCounts.han > 0 && subCounts.latin > 0) {
            val subLatin = latinWord.findAll(candidate)
            val iter = subLatin.iterator()
            if (iter.hasNext()) {
                hasMixedLatinHan = true
                val mainLatin = main.latinTokens
                if (mainLatin.isNotEmpty()) {
                    mirroredLatin = true
                    while (iter.hasNext()) {
                        if (iter.next().value.lowercase() !in mainLatin) {
                            mirroredLatin = false
                            break
                        }
                    }
                }
            }
        }

        var exactGroupCountMatch = false
        var syllableAligned = false
        var score = 0.0

        if (hasMultiSpace) {
            score += 2.0
            if (multiSpaceCount >= 2) score += 0.5
        }

        if (isHangulMain && mainGroups.size >= 2 && subGroups.size >= 2) {
            if (subGroups.size == mainGroups.size) {
                exactGroupCountMatch = true
                val alignment = measureGroupAlignment(mainGroups, subGroups)
                if (mainGroups.size >= 3 && alignment.nearRatio >= 0.75) {
                    score += 2.5
                    syllableAligned = true
                } else if (alignment.exactRatio >= 0.65) {
                    score += 1.5
                    syllableAligned = true
                }
            } else if (subGroups.size >= 4 &&
                kotlin.math.abs(subGroups.size - mainGroups.size) <= 1 &&
                subHanOnlyCount >= 2 && avgHanGroupLen <= 2.2
            ) {
                score += 1.0
            }
        }

        val fragmentedHan = when {
            subHanOnlyCount >= 4 && avgHanGroupLen <= 1.8 -> {
                score += 1.5
                true
            }
            subHanOnlyCount >= 3 && shortHanRatio >= 0.75 -> {
                score += 1.0
                false
            }
            singleHanCount >= 3 -> {
                score += 0.75
                false
            }
            else -> false
        }

        if (mirroredLatin && (hasMultiSpace || subGroups.size >= 4 || (subHanOnlyCount >= 3 && shortHanRatio >= 0.75))) {
            score += 1.0
        }
        if (hasMixedLatinHan && hasMultiSpace) {
            score += 0.5
        }

        if (isHangulMain && subGroups.size >= 3 && mainCounts.hangul > 0) {
            val ratio = subCounts.han.toDouble() / mainCounts.hangul
            if (ratio in 0.75..1.30) score += 0.5
        }

        if (subGroups.size == 1 && !hasMultiSpace && subCounts.han >= 4) {
            score -= 1.0
        }

        val hasStrongSignal = hasMultiSpace || syllableAligned || fragmentedHan ||
            (mirroredLatin && exactGroupCountMatch)

        return RomanizationEvidence(
            score = score,
            isHangulMain = isHangulMain,
            hasMultiSpace = hasMultiSpace,
            exactGroupCountMatch = exactGroupCountMatch,
            hasStrongSignal = hasStrongSignal,
        )
    }

    private fun splitMeaningfulGroups(text: String): List<MeaningfulGroup> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        val tokens = trimmed.split(whitespaceRuns)
        val result = ArrayList<MeaningfulGroup>(tokens.size)
        for (token in tokens) {
            if (token.isEmpty()) continue
            val counts = scriptCounts(token)
            if (counts.han + counts.hangul + counts.kana + counts.latin > 0) {
                result.add(MeaningfulGroup(token, counts))
            }
        }
        return result
    }

    private fun measureGroupAlignment(mainGroups: List<MeaningfulGroup>, subGroups: List<MeaningfulGroup>): GroupAlignment {
        var compared = 0
        var exact = 0
        var near = 0
        for (i in mainGroups.indices) {
            val mainGroup = mainGroups[i]
            val subGroup = subGroups[i]
            val mainC = mainGroup.counts
            val subC = subGroup.counts
            when {
                mainC.hangul > 0 && mainC.latin == 0 && subC.han > 0 && subC.latin == 0 -> {
                    compared++
                    val diff = kotlin.math.abs(mainC.hangul - subC.han)
                    if (diff == 0) exact++
                    if (diff <= 1) near++
                }
                mainC.latin > 0 && mainC.hangul == 0 && subC.latin > 0 && subC.han == 0 -> {
                    compared++
                    val mainWords = latinWord.findAll(mainGroup.text).joinToString(" ") { it.value.lowercase() }
                    val subWords = latinWord.findAll(subGroup.text).joinToString(" ") { it.value.lowercase() }
                    if (mainWords == subWords) {
                        exact++
                        near++
                    }
                }
            }
        }
        return if (compared == 0) GroupAlignment(0.0, 0.0)
        else GroupAlignment(exact.toDouble() / compared, near.toDouble() / compared)
    }

    private fun scriptCounts(text: String): ScriptCounts {
        var han = 0
        var hangul = 0
        var kana = 0
        var latin = 0
        var offset = 0
        while (offset < text.length) {
            val point = text.codePointAt(offset)
            when (Character.UnicodeScript.of(point)) {
                Character.UnicodeScript.HAN -> han++
                Character.UnicodeScript.HANGUL -> hangul++
                Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> kana++
                Character.UnicodeScript.LATIN -> latin++
                else -> Unit
            }
            offset += Character.charCount(point)
        }
        return ScriptCounts(han, hangul, kana, latin)
    }

    private class MeaningfulGroup(val text: String, val counts: ScriptCounts)
    private data class ScriptCounts(val han: Int, val hangul: Int, val kana: Int, val latin: Int)
    private data class GroupAlignment(val exactRatio: Double, val nearRatio: Double)
    private data class RowAnalysis(
        val line: LyricLine,
        val candidates: List<String>,
        val evidence: List<RomanizationEvidence>,
    )
}
