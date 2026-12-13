package com.vlcxplayer.app.ui.library

import java.text.Normalizer
import java.util.Locale

private val accents = Regex("\\p{M}+")
private val separators = Regex("[^\\p{L}\\p{N}]+")

internal fun normalizeLibrarySearch(text: String): String =
    Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFKD)
        .replace(accents, "")
        .replace(separators, " ")
        .trim()

internal fun librarySearchMatches(indexedText: String, queryWords: List<String>): Boolean =
    queryWords.all { it in indexedText }

internal fun librarySearchWords(query: String): List<String> =
    normalizeLibrarySearch(query).split(' ').filter(String::isNotEmpty)

internal fun compareEpisodeNames(first: String, second: String): Int {
    val a = first.lowercase(Locale.ROOT)
    val b = second.lowercase(Locale.ROOT)
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        if (a[i] in '0'..'9' && b[j] in '0'..'9') {
            val aEnd = (i until a.length).firstOrNull { a[it] !in '0'..'9' } ?: a.length
            val bEnd = (j until b.length).firstOrNull { b[it] !in '0'..'9' } ?: b.length
            val significantA = (i until aEnd).firstOrNull { a[it] != '0' } ?: aEnd
            val significantB = (j until bEnd).firstOrNull { b[it] != '0' } ?: bEnd
            val sizeOrder = (aEnd - significantA).compareTo(bEnd - significantB)
            if (sizeOrder != 0) return sizeOrder
            for (offset in 0 until aEnd - significantA) {
                val charOrder = a[significantA + offset].compareTo(b[significantB + offset])
                if (charOrder != 0) return charOrder
            }
            i = aEnd
            j = bEnd
        } else {
            val charOrder = a[i++].compareTo(b[j++])
            if (charOrder != 0) return charOrder
        }
    }
    if (i < a.length) return 1
    if (j < b.length) return -1
    return a.compareTo(b).takeIf { it != 0 } ?: first.compareTo(second)
}
