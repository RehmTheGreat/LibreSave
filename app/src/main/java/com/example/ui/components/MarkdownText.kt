package com.example.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.example.ui.theme.MonoFontFamily

sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class BulletItem(val text: String) : MarkdownBlock
    data class OrderedItem(val number: String, val text: String) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock
    data object Divider : MarkdownBlock
}

sealed interface InlineMarkdownSpan {
    data class Plain(val text: String) : InlineMarkdownSpan
    data class Bold(val text: String) : InlineMarkdownSpan
    data class Italic(val text: String) : InlineMarkdownSpan
    data class BoldItalic(val text: String) : InlineMarkdownSpan
    data class Strikethrough(val text: String) : InlineMarkdownSpan
    data class Code(val text: String) : InlineMarkdownSpan
}

/**
 * Pure Kotlin streaming-safe Markdown block parser (tested directly in JVM unit tests).
 */
fun parseMarkdownBlocks(raw: String): List<MarkdownBlock> {
    if (raw.isBlank()) return emptyList()
    val lines = raw.replace("\r\n", "\n").split("\n")
    val blocks = mutableListOf<MarkdownBlock>()
    val paragraphBuf = StringBuilder()

    fun flushParagraph() {
        val text = paragraphBuf.toString().trimEnd()
        if (text.isNotEmpty()) {
            blocks += MarkdownBlock.Paragraph(text)
            paragraphBuf.clear()
        }
    }

    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        // Fenced code block (streaming-safe: closes gracefully at EOF if still streaming)
        if (trimmed.startsWith("```")) {
            flushParagraph()
            val lang = trimmed.removePrefix("```").trim()
            val codeLines = mutableListOf<String>()
            i++
            while (i < lines.size && !lines[i].trim().startsWith("```")) {
                codeLines += lines[i]
                i++
            }
            if (i < lines.size && lines[i].trim().startsWith("```")) {
                i++
            }
            blocks += MarkdownBlock.CodeBlock(lang, codeLines.joinToString("\n"))
            continue
        }

        if (trimmed.isEmpty()) {
            flushParagraph()
            i++
            continue
        }

        if (trimmed == "---" || trimmed == "***" || trimmed == "___") {
            flushParagraph()
            blocks += MarkdownBlock.Divider
            i++
            continue
        }

        val headingMatch = Regex("^(#{1,3})\\s+(.+)$").matchEntire(trimmed)
        if (headingMatch != null) {
            flushParagraph()
            blocks += MarkdownBlock.Heading(
                level = headingMatch.groupValues[1].length,
                text = headingMatch.groupValues[2].trim()
            )
            i++
            continue
        }

        if (trimmed.startsWith("> ")) {
            flushParagraph()
            val quoteLines = mutableListOf<String>()
            while (i < lines.size && lines[i].trim().startsWith("> ")) {
                quoteLines += lines[i].trim().removePrefix("> ").trim()
                i++
            }
            blocks += MarkdownBlock.Quote(quoteLines.joinToString("\n"))
            continue
        }

        val bulletMatch = Regex("^[-*•]\\s+(.+)$").matchEntire(trimmed)
        if (bulletMatch != null) {
            flushParagraph()
            blocks += MarkdownBlock.BulletItem(bulletMatch.groupValues[1].trim())
            i++
            continue
        }

        val orderedMatch = Regex("^(\\d+)[.)]\\s+(.+)$").matchEntire(trimmed)
        if (orderedMatch != null) {
            flushParagraph()
            blocks += MarkdownBlock.OrderedItem(
                number = orderedMatch.groupValues[1],
                text = orderedMatch.groupValues[2].trim()
            )
            i++
            continue
        }

        if (paragraphBuf.isNotEmpty()) paragraphBuf.append("\n")
        paragraphBuf.append(line)
        i++
    }
    flushParagraph()
    return blocks
}

/**
 * Pure Kotlin streaming-safe inline Markdown parser.
 * Supports `inline code`, ***bold italic***, **bold**, __bold__, *italic*, ~~strikethrough~~.
 * Mid-stream unclosed markers degrade gracefully to clean text without crashing or showing raw junk.
 */
fun parseInlineMarkdown(text: String): List<InlineMarkdownSpan> {
    if (text.isEmpty()) return emptyList()
    val spans = mutableListOf<InlineMarkdownSpan>()
    val plain = StringBuilder()

    fun flushPlain() {
        if (plain.isNotEmpty()) {
            spans += InlineMarkdownSpan.Plain(plain.toString())
            plain.clear()
        }
    }

    var i = 0
    val n = text.length
    while (i < n) {
        // Inline code: `...`
        if (text[i] == '`') {
            val end = text.indexOf('`', i + 1)
            if (end > i + 1) {
                flushPlain()
                spans += InlineMarkdownSpan.Code(text.substring(i + 1, end))
                i = end + 1
                continue
            } else if (i == n - 1) {
                // Streaming trailing backtick — omit raw tick cleanly
                i++
                continue
            }
        }

        // Bold italic: ***...***
        if (i + 2 < n && text.startsWith("***", i)) {
            val end = text.indexOf("***", i + 3)
            if (end > i + 3) {
                flushPlain()
                spans += InlineMarkdownSpan.BoldItalic(text.substring(i + 3, end))
                i = end + 3
                continue
            } else {
                // Mid-stream unclosed ***: render rest as bold italic
                flushPlain()
                val rest = text.substring(i + 3)
                if (rest.isNotEmpty()) spans += InlineMarkdownSpan.BoldItalic(rest)
                return spans
            }
        }

        // Bold: **...** or __...__
        if (i + 1 < n && (text.startsWith("**", i) || text.startsWith("__", i))) {
            val delim = text.substring(i, i + 2)
            val end = text.indexOf(delim, i + 2)
            if (end > i + 2) {
                flushPlain()
                spans += InlineMarkdownSpan.Bold(text.substring(i + 2, end))
                i = end + 2
                continue
            } else {
                // Mid-stream unclosed **: style remaining text as bold without leaking raw "**"
                flushPlain()
                val rest = text.substring(i + 2)
                if (rest.isNotEmpty()) spans += InlineMarkdownSpan.Bold(rest)
                return spans
            }
        }

        // Strikethrough: ~~...~~
        if (i + 1 < n && text.startsWith("~~", i)) {
            val end = text.indexOf("~~", i + 2)
            if (end > i + 2) {
                flushPlain()
                spans += InlineMarkdownSpan.Strikethrough(text.substring(i + 2, end))
                i = end + 2
                continue
            }
        }

        // Italic: *...* (only when not surrounded by spaces like "2 * 3")
        if (text[i] == '*' && i + 1 < n && !text[i + 1].isWhitespace()) {
            val end = text.indexOf('*', i + 1)
            if (end > i + 1 && !text[end - 1].isWhitespace()) {
                flushPlain()
                spans += InlineMarkdownSpan.Italic(text.substring(i + 1, end))
                i = end + 1
                continue
            }
        }

        plain.append(text[i])
        i++
    }
    flushPlain()
    return spans
}

@Composable
fun MarkdownText(
    markdown: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier
) {
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val codeBg = MaterialTheme.colorScheme.surfaceContainerHighest
    val codeFg = MaterialTheme.colorScheme.onSurface
    val quoteAccent = MaterialTheme.colorScheme.primary
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val clipboard = LocalClipboardManager.current

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.Heading -> {
                    val scale = when (block.level) {
                        1 -> 1.24f
                        2 -> 1.14f
                        else -> 1.06f
                    }
                    val headingStyle = style.copy(
                        fontSize = style.fontSize * scale,
                        lineHeight = style.lineHeight * scale,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = buildInlineAnnotatedString(block.text, codeBg, codeFg),
                        style = headingStyle,
                        color = color
                    )
                }

                is MarkdownBlock.Paragraph -> {
                    Text(
                        text = buildInlineAnnotatedString(block.text, codeBg, codeFg),
                        style = style,
                        color = color
                    )
                }

                is MarkdownBlock.BulletItem -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = "•",
                            style = style.copy(fontWeight = FontWeight.Bold),
                            color = quoteAccent,
                            modifier = Modifier.padding(end = 8.dp)
                        )
                        Text(
                            text = buildInlineAnnotatedString(block.text, codeBg, codeFg),
                            style = style,
                            color = color,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                is MarkdownBlock.OrderedItem -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = "${block.number}.",
                            style = style.copy(fontWeight = FontWeight.SemiBold),
                            color = quoteAccent,
                            modifier = Modifier.padding(end = 6.dp)
                        )
                        Text(
                            text = buildInlineAnnotatedString(block.text, codeBg, codeFg),
                            style = style,
                            color = color,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                is MarkdownBlock.Quote -> {
                    Text(
                        text = buildInlineAnnotatedString(block.text, codeBg, codeFg),
                        style = style.copy(fontStyle = FontStyle.Italic),
                        color = mutedColor,
                        modifier = Modifier
                            .fillMaxWidth()
                            .drawBehind {
                                drawLine(
                                    color = quoteAccent,
                                    start = Offset(2.dp.toPx(), 0f),
                                    end = Offset(2.dp.toPx(), size.height),
                                    strokeWidth = 3.dp.toPx()
                                )
                            }
                            .padding(start = 12.dp, top = 2.dp, bottom = 2.dp)
                    )
                }

                is MarkdownBlock.Divider -> {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )
                }

                is MarkdownBlock.CodeBlock -> {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = codeBg,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = block.language.ifBlank { "code" },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = mutedColor
                                )
                                IconButton(
                                    onClick = { clipboard.setText(AnnotatedString(block.code)) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ContentCopy,
                                        contentDescription = "Copy code",
                                        tint = mutedColor,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = block.code,
                                style = style.copy(
                                    fontFamily = MonoFontFamily,
                                    fontSize = style.fontSize * 0.88f,
                                    lineHeight = style.lineHeight * 0.88f
                                ),
                                color = codeFg,
                                modifier = Modifier.horizontalScroll(rememberScrollState())
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun buildInlineAnnotatedString(
    text: String,
    codeBg: Color,
    codeFg: Color
): AnnotatedString {
    val spans = parseInlineMarkdown(text)
    return buildAnnotatedString {
        spans.forEach { span ->
            when (span) {
                is InlineMarkdownSpan.Plain -> append(span.text)
                is InlineMarkdownSpan.Bold -> {
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                    append(span.text)
                    pop()
                }
                is InlineMarkdownSpan.Italic -> {
                    pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                    append(span.text)
                    pop()
                }
                is InlineMarkdownSpan.BoldItalic -> {
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic))
                    append(span.text)
                    pop()
                }
                is InlineMarkdownSpan.Strikethrough -> {
                    pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                    append(span.text)
                    pop()
                }
                is InlineMarkdownSpan.Code -> {
                    pushStyle(
                        SpanStyle(
                            fontFamily = MonoFontFamily,
                            background = codeBg,
                            color = codeFg
                        )
                    )
                    append(" ${span.text} ")
                    pop()
                }
            }
        }
    }
}
