/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * DlsiteSectionsTest.kt is part of Auxio.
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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.webdav.NdJson

/**
 * The four fixtures are verbatim slices of live DLsite pages fetched on 2026-11-19; every one of
 * them is the Nuxt template. `expected_*.json` is what the PC pipeline's own functions produce on
 * the same slices, so this pins the port against the format's author rather than against guesses.
 */
class DlsiteSectionsTest {

    private fun resource(name: String): String =
        javaClass.getResourceAsStream("/dlsite/$name")!!.use { stream ->
            stream.readBytes().toString(Charsets.UTF_8)
        }

    private fun expectedSections(code: String): List<Map<String, Any?>> {
        val json = NdJson.parseObject(resource("expected_$code.json"))
        @Suppress("UNCHECKED_CAST")
        return (json["sections"] as List<Map<String, Any?>>)
    }

    private fun expectedCast(code: String): List<String> {
        val json = NdJson.parseObject(resource("expected_$code.json"))
        return (json["cast_names"] as List<*>).map { it.toString() }
    }

    private fun assertMatchesPc(code: String) {
        val sections = extractSections(Html.parse(resource("fixture_$code.html")))
        val expected = expectedSections(code)
        assertEquals("$code 分节数", expected.size, sections.size)
        for ((index, want) in expected.withIndex()) {
            val got = sections[index]
            assertEquals("$code 第 ${index + 1} 节标题", want["heading"], got.heading)
            assertEquals("$code 第 ${index + 1} 节类别", want["kind"], got.kind)
            assertEquals("$code 第 ${index + 1} 节正文", want["text"], got.text)
        }
        assertEquals("$code 人物名", expectedCast(code), DlsiteCast.derive(sections))
    }

    @Test fun translatedEditionMatchesPc() = assertMatchesPc("RJ01742637")

    @Test
    fun promoBlocksSurviveExtraction() {
        // 导购块留在文件里、由展示端滤掉，和 PC 的正文口径一致；人物材料那条线才会 skip 它们。
        val sections = extractSections(Html.parse(resource("fixture_RJ01562975.html")))
        assertEquals(3, sections.count { it.kind == "promo" })
        assertMatchesPc("RJ01562975")
    }

    @Test fun chineseTranslatedEditionMatchesPc() = assertMatchesPc("RJ01398252")

    @Test fun literaryHeadingsMatchPc() = assertMatchesPc("RJ01440259")

    @Test
    fun emptyBodyBlocksAreDropped() {
        // RJ01562975 的第二个「キャラクター」块和四份页面的「作品画像」块都只有图没有正文。
        for (code in listOf("RJ01742637", "RJ01562975", "RJ01398252", "RJ01440259")) {
            val sections = extractSections(Html.parse(resource("fixture_$code.html")))
            assertTrue("$code 有空正文块", sections.all { it.text.isNotBlank() })
            assertTrue("$code 有作品画像块", sections.none { it.heading == "作品画像" })
        }
    }

    @Test
    fun productJsonLdIsReadable() {
        val ld = productJsonLd(Html.parse(resource("fixture_RJ01742637.html")))
        assertNotNull(ld)
        assertEquals("RJ01742637", ld!!["sku"])
        assertEquals("Product", ld["@type"])
        val brand = ld["brand"] as Map<*, *>
        // 页面 JSON-LD 的 brand 是原社团，和 API 的卖方（翻译组）不是同一个，原社团反查要用它兜底。
        assertEquals("もらるはざーど", brand["name"])
        val offers = ld["offers"] as Map<*, *>
        assertEquals("1100", jsonInt(offers["price"]).toString())
        assertEquals("InStock", (offers["availability"] as String).substringAfterLast('/'))
    }

    @Test
    fun legacyWorkPartsContainerStillWorks() {
        val html =
            """
            <div class="work_parts_container">
              <div class="work_parts type_story">
                <h3 class="work_parts_heading">あらすじ</h3>
                <div class="work_parts_area"><p>第一段。</p><p>第二段。</p></div>
              </div>
              <div class="work_parts">
                <h3 class="work_parts_heading">キャラクター</h3>
                <div class="work_parts_area">名前：あかり<br>年齢：18歳</div>
              </div>
              <div class="work_parts">
                <h3 class="work_parts_heading">空の節</h3>
                <div class="work_parts_area">   </div>
              </div>
            </div>
            """
                .trimIndent()
        val sections = extractSections(Html.parse(html))
        assertEquals(listOf("story", "cast"), sections.map { it.kind })
        assertEquals(listOf("あらすじ", "キャラクター"), sections.map { it.heading })
        // PC 的老容器路径用的是 get_text()（无分隔符），段落之间不留换行；这里跟着它。
        assertEquals("第一段。第二段。", sections[0].text)
    }

    @Test
    fun bareWorkPartsAreaStillWorks() {
        val html = """<div class="work_parts_area">本文だけ。</div>"""
        val sections = extractSections(Html.parse(html))
        assertEquals(1, sections.size)
        assertEquals("", sections[0].heading)
        assertEquals("本文だけ。", sections[0].text)
    }

    @Test
    fun workMainAreaFallback() {
        val html = """<div id="work_main_area"><p>壳页正文。</p></div>"""
        val sections = extractSections(Html.parse(html))
        assertEquals(listOf("壳页正文。"), sections.map { it.text })
    }

    @Test
    fun itempropDescriptionFallback() {
        val html = """<meta itemprop="description" content="あらすじ&#10;第二行">"""
        val sections = extractSections(Html.parse(html))
        assertEquals(listOf("あらすじ\n第二行"), sections.map { it.text })
    }

    @Test
    fun jsonLdDescriptionIsLastResort() {
        val html =
            """
            <script type="application/ld+json">{"@type":"BreadcrumbList"}</script>
            <script type="application/ld+json">{"@type":"Product","description":"只剩简介。"}</script>
            """
                .trimIndent()
        val sections = extractSections(Html.parse(html))
        assertEquals(listOf("只剩简介。"), sections.map { it.text })
    }

    @Test
    fun nothingOnThePageYieldsNoSections() {
        assertTrue(
            extractSections(Html.parse("<html><body><p> unrelated </p></body></html>")).isEmpty()
        )
    }

    @Test
    fun cleanBodyNormalizesSeparatorsAndBlankRuns() {
        assertEquals("a\nb", cleanBody("a\u2028b"))
        assertEquals("a\nb", cleanBody("a \n\t \n b"))
        // PC 的软换行规则把后续换行一起吃掉，所以连续空行也只剩一个换行；\n{3,} 那条是它留下的兜底。
        assertEquals("a\nb", cleanBody("a\n\n\n\n\nb"))
        assertEquals("a\nb", cleanBody("  a\nb  "))
    }

    @Test
    fun htmlParserHandlesEntitiesVoidTagsAndRawText() {
        val root =
            Html.parse(
                """
                <html><body>
                <!-- <div class="fake">comment</div> -->
                <p>A &amp; B &lt;tag&gt; &#65; &nbsp;C</p>
                <p>line<br>break<img src="x.png">after</p>
                <script>if (a < b && c > d) { var s = "</div>"; }</script>
                <div class="a  b">x</div>
                </body></html>
                """
                    .trimIndent()
            )
        val paragraphs = root.findAll { it.tag == "p" }
        assertEquals(2, paragraphs.size)
        assertEquals("A & B <tag> A " + Char(0xA0) + "C", paragraphs[0].text())
        assertEquals("linebreakafter", paragraphs[1].text())
        assertEquals(
            "if (a < b && c > d) { var s = \"</div>\"; }",
            root.find { it.tag == "script" }!!.text(),
        )
        assertTrue(root.findByClass("b").single().hasClass("a"))
        assertNull(root.find { it.hasClass("fake") })
    }

    @Test
    fun htmlParserAutoClosesTableCellsAndParagraphs() {
        val root =
            Html.parse(
                "<table><tr><td>one<td>two<tr><td>three</table><p>para<div>block</div><p>next"
            )
        val rows = root.findAll { it.tag == "tr" }
        assertEquals(2, rows.size)
        assertEquals(listOf("one", "two"), rows[0].findAll { it.tag == "td" }.map { it.text() })
        assertEquals(listOf("three"), rows[1].findAll { it.tag == "td" }.map { it.text() })
        val paragraphs = root.findAll { it.tag == "p" }
        assertEquals(listOf("para", "next"), paragraphs.map { it.text() })
        // 块级元素把没闭合的 p 顶掉，div 是 p 的兄弟而不是孩子。
        assertEquals("block", root.find { it.tag == "div" }!!.text())
        assertNull(paragraphs[0].find { it.tag == "div" })
    }

    @Test
    fun htmlParserKeepsQuotedAngleBracketsInAttributes() {
        val root = Html.parse("""<a href="/work/=/product_id/RJ1.html?x=a>b" title="t">link</a>""")
        val anchor = root.find { it.tag == "a" }!!
        assertEquals("/work/=/product_id/RJ1.html?x=a>b", anchor.attr("href"))
        assertEquals("link", anchor.text())
    }

    @Test
    fun textSeparatorAndStripMatchBeautifulSoup() {
        val heading = Html.parse("<h3> あらすじ </h3>").find { it.tag == "h3" }!!
        assertEquals(" あらすじ ", heading.text())
        assertEquals("あらすじ", heading.text(" ", strip = true))
        val joined = Html.parse("<h3><span>あらすじ</span><em>概要</em></h3>").find { it.tag == "h3" }!!
        assertEquals("あらすじ概要", joined.text())
        assertEquals("あらすじ 概要", joined.text(" ", strip = true))
    }

    @Test
    fun unicodeShorthandsMatchPythonNotAscii() {
        // 安卓的 ICU 引擎不收 (?U)，uRegex 把 \s \w \d 展开成显式 Unicode 类。这里直接量展开后
        // 的语义：全角空格/行分隔符算空白，汉字算词字符，全角数字算数字——和 Python3 默认一致。
        val ws = uRegex("\\s")
        assertTrue(ws.matches(" "))
        assertTrue(ws.matches("\u3000"))
        assertTrue(ws.matches("\u2028"))
        assertTrue(ws.matches("\u00a0"))
        assertTrue(!ws.matches("a"))

        val word = uRegex("\\w")
        assertTrue(word.matches("漢"))
        assertTrue(word.matches("あ"))
        assertTrue(word.matches("a"))
        assertTrue(word.matches("1"))
        assertTrue(word.matches("_"))
        assertTrue(!word.matches("・"))
        assertTrue(!word.matches(" "))

        val digit = uRegex("\\d")
        assertTrue(digit.matches("5"))
        assertTrue(digit.matches("５"))
        assertTrue(!digit.matches("a"))

        val nonSpace = uRegex("\\S")
        assertTrue(nonSpace.matches("a"))
        assertTrue(!nonSpace.matches("\u3000"))
    }

    @Test
    fun unicodeShorthandsSpliceInsideCharacterClasses() {
        // 类内的 \s \w 只拼进类内容、不再套一层方括号；类外的照旧。混排汉字与全角空格要能整条命中。
        val mixed = uRegex("^[\\w\\s]+$")
        assertTrue(mixed.matches("漢字 あ"))
        assertTrue(mixed.matches("ａｂ\u3000ｃ"))
        assertTrue(!mixed.matches("漢字・あ"))

        val negated = uRegex("[^\\w\\s]")
        assertTrue(negated.matches("・"))
        assertTrue(!negated.matches("漢"))
        assertTrue(!negated.matches("\u3000"))

        // 转义对成对拷贝：\[ \\ \1 不会被展开器误读。
        val bracket = uRegex("^\\s*\\[([^\\]]+)\\]")
        assertEquals("中身", bracket.find("  [中身] tail")!!.groupValues[1])
    }
}
