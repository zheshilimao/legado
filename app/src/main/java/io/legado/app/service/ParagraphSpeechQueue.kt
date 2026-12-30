package io.legado.app.service

import io.legado.app.constant.AppPattern
import io.legado.app.ui.book.read.paragraph.ParagraphItem

/** Keep a paragraph intact unless the engine's UTF-16 input limit requires a split. */
internal fun speechChunkEnd(text: String, start: Int, limit: Int): Int {
    require(limit >= 2)
    if (text.length - start <= limit) return text.length
    val end = start + limit
    var wordEnd = -1
    for (i in end - 1 downTo start) {
        when (text[i]) {
            '。', '！', '？', '；', '，', '!', '?', ';', '\n' -> return i + 1
            '.', ',' -> {
                // Leave decimals and thousands separators inside the number.
                if (i == 0 || !text[i - 1].isDigit() || !text[i + 1].isDigit()) return i + 1
            }
            ' ' -> if (wordEnd == -1 && i > start) wordEnd = i + 1
        }
    }
    if (wordEnd != -1) return wordEnd
    return if (Character.isHighSurrogate(text[end - 1]) && Character.isLowSurrogate(text[end])) {
        end - 1
    } else end
}

/**
 * Soft segmentation for long MiMo voice-clone paragraphs. Prefer the last natural
 * sentence ending within the limit, then fall back to the existing punctuation-aware split.
 * A very short leading sentence is skipped so the first chunk still carries enough audio
 * to cover synthesis of the next chunk.
 */
internal fun speechSentenceChunkEnd(text: String, start: Int, limit: Int): Int {
    require(limit >= 2)
    if (text.length - start <= limit) return text.length
    val end = start + limit
    var sentenceEnd = -1
    var index = start
    while (index < end) {
        val ch = text[index]
        val isEnding = when (ch) {
            '。', '！', '？', '；', '!', '?', ';', '\n' -> true
            '.' -> index == 0 || !text[index - 1].isDigit() || !text[index + 1].isDigit()
            else -> false
        }
        if (isEnding) {
            var cut = index + 1
            while (cut < end && (text[cut] in "。！？；.!?;" || text[cut] in CLOSING_QUOTES)) {
                cut++
            }
            sentenceEnd = cut
            index = cut
        } else {
            index++
        }
    }
    val minimum = (limit / 3).coerceAtLeast(1)
    if (sentenceEnd - start >= minimum) return sentenceEnd
    return speechChunkEnd(text, start, limit)
}

private const val CLOSING_QUOTES = "”’）)》〉」』】\"')]}"

internal fun splitSpeechTextForLimit(text: String, limit: Int): List<String> {
    require(limit >= 2)
    if (text.length <= limit) return listOf(text)
    return buildList {
        var start = 0
        while (start < text.length) {
            val end = speechSentenceChunkEnd(text, start, limit)
            add(text.substring(start, end))
            start = end
        }
    }
}

internal data class ParagraphSpeechItem(
    val item: ParagraphItem,
    val textStart: Int,
    val text: String
)

/** Keeps display-item identity and canonical offsets when an engine requires chunks. */
internal object ParagraphSpeechQueue {
    private val silentChunk = Regex("^(\\s|\\p{C}|\\p{P}|\\p{Z})+$")

    fun adjacentItemStart(items: List<ParagraphSpeechItem>, currentIndex: Int, next: Boolean): Int? {
        val currentId = items.getOrNull(currentIndex)?.item?.id ?: return null
        val indices = if (next) currentIndex + 1..items.lastIndex else currentIndex - 1 downTo 0
        val adjacentId = indices.firstOrNull { items[it].item.id != currentId }
            ?.let { items[it].item.id } ?: return null
        return items.indexOfFirst { it.item.id == adjacentId }.takeIf { it >= 0 }
    }

    /** Limit complete readable display items, rather than an engine's speech chunks. */
    fun buildPrefetch(
        items: List<ParagraphItem>,
        maxInputLength: Int,
        itemLimit: Int = TTS_PREFETCH_SEGMENT_LIMIT,
        maxChapterPosition: Int? = null,
        sentenceBoundary: Boolean = false,
    ): List<ParagraphSpeechItem> {
        require(maxInputLength >= 2)
        require(itemLimit >= 0)
        return items.asSequence()
            .filter { maxChapterPosition == null || it.chapterPosition < maxChapterPosition }
            .map { build(listOf(it), maxInputLength, sentenceBoundary) }
            .filter { it.isNotEmpty() }
            .take(itemLimit)
            .flatten()
            .toList()
    }

    fun build(
        items: List<ParagraphItem>,
        maxInputLength: Int,
        sentenceBoundary: Boolean = false,
    ): List<ParagraphSpeechItem> {
        require(maxInputLength >= 2)
        return items.flatMap { item ->
            val original = item.text.toString()
            val text = if (item.isTableRow) original.replace('│', ' ').replace('┃', ' ') else original
            if (item.isImage || text.isBlank() || text.matches(AppPattern.notReadAloudRegex)) {
                emptyList()
            } else {
                val chunks = arrayListOf<ParagraphSpeechItem>()
                var start = 0
                while (start < text.length) {
                    val end = if (sentenceBoundary) {
                        speechSentenceChunkEnd(text, start, maxInputLength)
                    } else {
                        speechChunkEnd(text, start, maxInputLength)
                    }
                    val chunk = text.substring(start, end)
                    if (!chunk.matches(silentChunk)) {
                        chunks.add(ParagraphSpeechItem(item, start, chunk))
                    }
                    start = end
                }
                chunks
            }
        }
    }
}
