/*
 * Copyright (c) 2026 Auxio Project
 * Html.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
 
package org.oxycblt.auxio.webdav.doujin

import org.apache.commons.text.StringEscapeUtils

/**
 * One element of a DLsite page, or a `#text` leaf holding [data].
 *
 * Only what the fetcher needs is implemented: find nodes by class/itemprop, read a whole block's
 * text, and tell whether a node sits inside an unrendered `<template>` branch. The repository has
 * no HTML parser and adding one offline is not possible, so this is a small tree of its own.
 */
internal class HtmlNode(val tag: String, val attrs: Map<String, String> = emptyMap()) {
    val children = ArrayList<HtmlNode>()
    var parent: HtmlNode? = null
    var data: String = ""

    fun attr(name: String): String = attrs[name].orEmpty()

    fun hasClass(name: String): Boolean = attr("class").split(CLASS_SPLIT).contains(name)

    /** DLsite's own buy button is `btn_cart btn_...`, so a class test is a substring test. */
    fun classMatches(pattern: Regex): Boolean = pattern.containsMatchIn(attr("class"))

    fun findAll(predicate: (HtmlNode) -> Boolean): List<HtmlNode> {
        val out = ArrayList<HtmlNode>()
        walk { if (it !== this && predicate(it)) out.add(it) }
        return out
    }

    fun find(predicate: (HtmlNode) -> Boolean): HtmlNode? {
        var found: HtmlNode? = null
        walk {
            if (found == null && it !== this && predicate(it)) {
                found = it
            }
        }
        return found
    }

    fun findByClass(name: String): List<HtmlNode> = findAll { it.hasClass(name) }

    fun findParent(predicate: (HtmlNode) -> Boolean): HtmlNode? {
        var node = parent
        while (node != null) {
            if (predicate(node)) {
                return node
            }
            node = node.parent
        }
        return null
    }

    /**
     * Every descendant text leaf in document order, joined by [separator] the way BeautifulSoup's
     * `get_text(separator)` does; [strip] additionally trims each leaf and drops the empty ones,
     * which is `get_text(separator, strip=True)`. `<br>` contributes nothing on its own: the pages
     * put a real newline after each one, and [cleanBody] folds the runs afterwards.
     */
    fun text(separator: String = "", strip: Boolean = false): String {
        val sb = StringBuilder()
        var first = true
        walk {
            if (it.tag == TEXT_TAG) {
                val piece = if (strip) it.data.trim() else it.data
                if (piece.isNotEmpty()) {
                    if (!first && separator.isNotEmpty()) {
                        sb.append(separator)
                    }
                    sb.append(piece)
                    first = false
                }
            }
        }
        return sb.toString()
    }

    private fun walk(action: (HtmlNode) -> Unit) {
        val stack = ArrayDeque<HtmlNode>()
        stack.addLast(this)
        while (stack.isNotEmpty()) {
            val node = stack.removeLast()
            action(node)
            for (i in node.children.indices.reversed()) {
                stack.addLast(node.children[i])
            }
        }
    }

    companion object {
        const val TEXT_TAG = "#text"
        private val CLASS_SPLIT = Regex("\\s+")
    }
}

/** Builds an [HtmlNode] tree out of a page. Malformed markup is tolerated, never thrown on. */
internal object Html {
    private val VOID =
        setOf(
            "area",
            "base",
            "br",
            "col",
            "embed",
            "hr",
            "img",
            "input",
            "link",
            "meta",
            "param",
            "source",
            "track",
            "wbr",
        )

    /**
     * Content is markup-free text: parsing tags inside a JS bundle would invent a whole fake page.
     */
    private val RAW_TEXT = setOf("script", "style")

    /** A second one of these closes the previous, which DLsite's tables and lists rely on. */
    private val CLOSES_PREVIOUS = setOf("p", "li", "dt", "dd", "option", "tr", "td", "th")

    private val TABLE_CELL = setOf("td", "th")

    private val BLOCK =
        setOf(
            "div",
            "section",
            "p",
            "ul",
            "ol",
            "table",
            "h1",
            "h2",
            "h3",
            "h4",
            "h5",
            "h6",
            "article",
            "header",
            "footer",
            "aside",
            "nav",
            "blockquote",
            "pre",
        )

    fun parse(html: String): HtmlNode {
        val root = HtmlNode("#root")
        var current = root
        var i = 0
        while (i < html.length) {
            val open = html.indexOf('<', i)
            if (open < 0) {
                appendText(current, html.substring(i))
                break
            }
            if (open > i) {
                appendText(current, html.substring(i, open))
            }
            if (html.startsWith("<!--", open)) {
                val end = html.indexOf("-->", open + 4)
                i = if (end < 0) html.length else end + 3
                continue
            }
            if (html.startsWith("<!", open) || html.startsWith("<?", open)) {
                val end = html.indexOf('>', open)
                i = if (end < 0) html.length else end + 1
                continue
            }
            val end = tagEnd(html, open)
            if (end < 0) {
                appendText(current, html.substring(open))
                break
            }
            val inner = html.substring(open + 1, end)
            i = end + 1
            if (inner.startsWith("/")) {
                val name = inner.substring(1).trim().lowercase()
                var node: HtmlNode? = current
                while (node != null && node.tag != name) {
                    node = node.parent
                }
                if (node != null) {
                    current = node.parent ?: root
                }
                continue
            }
            val tag = parseTag(inner) ?: continue
            val node = HtmlNode(tag.name, tag.attrs)
            if (tag.name in CLOSES_PREVIOUS) {
                while (
                    current.tag == tag.name ||
                        (tag.name in TABLE_CELL && current.tag in TABLE_CELL) ||
                        (tag.name == "tr" && current.tag in TABLE_CELL)
                ) {
                    current = current.parent ?: root
                }
            } else if (tag.name in BLOCK && current.tag == "p") {
                current = current.parent ?: root
            }
            node.parent = current
            current.children.add(node)
            if (tag.name in RAW_TEXT) {
                val close = indexOfClosing(html, i, tag.name)
                val raw = if (close < 0) html.substring(i) else html.substring(i, close)
                val leaf = HtmlNode(HtmlNode.TEXT_TAG)
                leaf.data = raw
                leaf.parent = node
                node.children.add(leaf)
                i = if (close < 0) html.length else html.indexOf('>', close) + 1
                continue
            }
            if (!tag.selfClosing && tag.name !in VOID) {
                current = node
            }
        }
        return root
    }

    private fun appendText(parent: HtmlNode, raw: String) {
        if (raw.isEmpty()) {
            return
        }
        val leaf = HtmlNode(HtmlNode.TEXT_TAG)
        leaf.data = StringEscapeUtils.unescapeHtml4(raw)
        leaf.parent = parent
        parent.children.add(leaf)
    }

    /** The `>` that ends a tag, ignoring one inside a quoted attribute value. */
    private fun tagEnd(html: String, start: Int): Int {
        var quote = ' '
        for (i in start + 1 until html.length) {
            val c = html[i]
            when {
                quote != ' ' -> if (c == quote) quote = ' '
                c == '"' || c == '\'' -> quote = c
                c == '>' -> return i
            }
        }
        return -1
    }

    private fun indexOfClosing(html: String, from: Int, name: String): Int {
        var i = from
        while (i < html.length) {
            val at = html.indexOf("</", i)
            if (at < 0) {
                return -1
            }
            val rest = at + 2
            if (html.regionMatches(rest, name, 0, name.length, ignoreCase = true)) {
                val after = rest + name.length
                if (after >= html.length || html[after].isWhitespace() || html[after] == '>') {
                    return at
                }
            }
            i = at + 2
        }
        return -1
    }

    private class Tag(val name: String, val attrs: Map<String, String>, val selfClosing: Boolean)

    private fun parseTag(inner: String): Tag? {
        var i = 0
        while (i < inner.length && !inner[i].isWhitespace() && inner[i] != '/') {
            i++
        }
        val name = inner.substring(0, i).lowercase()
        if (name.isEmpty() || !name[0].isLetter()) {
            return null
        }
        val attrs = LinkedHashMap<String, String>()
        var selfClosing = false
        while (i < inner.length) {
            while (i < inner.length && inner[i].isWhitespace()) {
                i++
            }
            if (i >= inner.length) {
                break
            }
            if (inner[i] == '/') {
                selfClosing = true
                i++
                continue
            }
            val start = i
            while (
                i < inner.length && !inner[i].isWhitespace() && inner[i] != '=' && inner[i] != '/'
            ) {
                i++
            }
            val key = inner.substring(start, i).lowercase()
            if (key.isEmpty()) {
                i++
                continue
            }
            while (i < inner.length && inner[i].isWhitespace()) {
                i++
            }
            var value = ""
            if (i < inner.length && inner[i] == '=') {
                i++
                while (i < inner.length && inner[i].isWhitespace()) {
                    i++
                }
                if (i < inner.length && (inner[i] == '"' || inner[i] == '\'')) {
                    val quote = inner[i]
                    i++
                    val valueStart = i
                    while (i < inner.length && inner[i] != quote) {
                        i++
                    }
                    value = inner.substring(valueStart, i)
                    if (i < inner.length) {
                        i++
                    }
                } else {
                    val valueStart = i
                    while (i < inner.length && !inner[i].isWhitespace() && inner[i] != '/') {
                        i++
                    }
                    value = inner.substring(valueStart, i)
                }
            }
            attrs[key] = StringEscapeUtils.unescapeHtml4(value)
        }
        return Tag(name, attrs, selfClosing)
    }
}
