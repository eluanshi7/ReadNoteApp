package com.readnote.app.blog

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.util.Locale

object HtmlToMarkdown {
    private val BLOCK_TAGS = setOf(
        "p", "div", "section", "article", "header", "footer", "aside", "main", "figure",
        "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "blockquote", "pre", "table", "hr", "details"
    )

    fun fromNoteHtml(html: String): String {
        val doc = Jsoup.parse(html)
        val root = doc.selectFirst("article.note-content") ?: doc.body()
        root.select("script, style, svg, noscript, .note-banner, img").remove()
        val out = StringBuilder()
        blocks(root, out, "")
        return out.toString()
            .replace(Regex("[ \\t]+\n"), "\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    private fun blocks(parent: Element, out: StringBuilder, indent: String) {
        val inlineBuf = StringBuilder()
        fun flushInline() {
            val text = inlineBuf.toString().trim()
            if (text.isNotEmpty()) out.append(indent).append(text).append("\n\n")
            inlineBuf.setLength(0)
        }
        for (node in parent.childNodes()) {
            if (node is Element && isBlock(node)) {
                flushInline()
                block(node, out, indent)
            } else {
                inlineBuf.append(inline(node))
            }
        }
        flushInline()
    }

    private fun isBlock(e: Element): Boolean = e.tagName().lowercase(Locale.ROOT) in BLOCK_TAGS

    private fun block(e: Element, out: StringBuilder, indent: String) {
        when (val tag = e.tagName().lowercase(Locale.ROOT)) {
            in listOf("h1", "h2", "h3", "h4", "h5", "h6") -> {
                val level = tag[1].digitToInt().coerceAtLeast(2)
                val text = inlineChildren(e).trim()
                if (text.isNotEmpty()) out.append(indent).append("#".repeat(level)).append(' ').append(text).append("\n\n")
            }
            "ul", "ol" -> {
                list(e, out, indent, ordered = tag == "ol")
                out.append("\n")
            }
            "blockquote" -> {
                val inner = StringBuilder()
                blocks(e, inner, "")
                inner.toString().trim().lines().forEach { line ->
                    out.append(indent).append("> ").append(line).append("\n")
                }
                out.append("\n")
            }
            "pre" -> {
                val code = e.text()
                out.append(indent).append("```\n")
                code.lines().forEach { out.append(indent).append(it).append("\n") }
                out.append(indent).append("```\n\n")
            }
            "hr" -> out.append(indent).append("---\n\n")
            "table" -> table(e, out, indent)
            else -> {
                val text = inlineChildren(e).trim()
                if (text.isNotEmpty()) out.append(indent).append(text).append("\n\n")
                else blocks(e, out, indent)
            }
        }
    }

    private fun list(e: Element, out: StringBuilder, indent: String, ordered: Boolean) {
        var index = 1
        for (child in e.children()) {
            if (child.tagName().lowercase(Locale.ROOT) != "li") continue
            val marker = if (ordered) "${index++}. " else "- "
            val sb = StringBuilder()
            val subLists = mutableListOf<Element>()
            for (node in child.childNodes()) {
                if (node is Element && (node.tagName() == "ul" || node.tagName() == "ol")) {
                    subLists += node
                } else if (node is Element && node.tagName() == "p") {
                    sb.append(inlineChildren(node)).append(' ')
                } else {
                    sb.append(inline(node))
                }
            }
            out.append(indent).append(marker).append(sb.toString().trim()).append("\n")
            for (sub in subLists) {
                list(sub, out, indent + "  ", ordered = sub.tagName() == "ol")
            }
        }
    }

    private fun table(e: Element, out: StringBuilder, indent: String) {
        val rows = e.select("tr").map { tr ->
            tr.select("th, td").map { cell ->
                inlineChildren(cell).trim().replace("|", "\\|").replace("\n", " ")
            }
        }
        if (rows.isEmpty()) return
        val cols = rows.maxOf { it.size }
        if (cols == 0) return
        fun row(cells: List<String>): String =
            "| " + (0 until cols).joinToString(" | ") { cells.getOrElse(it) { "" } } + " |"
        out.append(indent).append(row(rows[0])).append("\n")
        out.append(indent).append("|").append(" --- |".repeat(cols)).append("\n")
        rows.drop(1).forEach { out.append(indent).append(row(it)).append("\n") }
        out.append("\n")
    }

    private fun inlineChildren(e: Element): String = e.childNodes().joinToString("") { inline(it) }

    private fun inline(node: Node): String = when (node) {
        is TextNode -> node.text()
        is Element -> when (node.tagName().lowercase(Locale.ROOT)) {
            "strong", "b" -> wrap("**", inlineChildren(node))
            "em", "i" -> wrap("*", inlineChildren(node))
            "del", "s" -> wrap("~~", inlineChildren(node))
            "code" -> "`" + node.text() + "`"
            "a" -> {
                val text = inlineChildren(node).trim()
                val href = node.attr("href")
                if (href.isNotBlank() && text.isNotEmpty()) "[$text]($href)" else text
            }
            "br" -> "\n"
            else -> inlineChildren(node)
        }
        else -> ""
    }

    private fun wrap(mark: String, s: String): String {
        val t = s.trim()
        return if (t.isEmpty()) "" else "$mark$t$mark"
    }
}
