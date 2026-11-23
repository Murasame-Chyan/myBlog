package com.murasame.util;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// BlogHtmlUtil 单元测试：覆盖清洗安全（SEC-01）、Markdown 能力（MD-01/MD-02）、
// 表格包裹（UI-03）与封面图提取（FLOW-03）。不依赖 Spring 上下文。
class BlogHtmlUtilTest {

    // ---------- SEC-01：数学公式回填必须先做 HTML 转义 ----------

    @Test
    void shouldEscapeScriptInDisplayMath() {
        String html = BlogHtmlUtil.toHtml("$$<script>alert(1)</script>$$");

        assertFalse(html.contains("<script"), "输出不能包含可执行的 <script 标签");
        assertTrue(html.contains("&lt;script&gt;"), "公式文本应被 HTML 转义后作为纯文本输出");
        Document doc = Jsoup.parseBodyFragment(html);
        assertTrue(doc.select("script").isEmpty(), "解析后不应存在 script 元素");
    }

    @Test
    void shouldEscapeImagePayloadInDisplayMath() {
        String html = BlogHtmlUtil.toHtml("$$<img src=x onerror=alert(1)>$$");

        assertFalse(html.contains("<img"), "输出不能包含可执行的 <img 标签");
        Document doc = Jsoup.parseBodyFragment(html);
        assertTrue(doc.select("img").isEmpty(), "解析后不应存在 img 元素");
        assertTrue(doc.select("[onerror]").isEmpty(), "不应产生 onerror 属性");
    }

    @Test
    void shouldEscapeSvgInInlineMath() {
        String html = BlogHtmlUtil.toHtml("$<svg onload=alert(1)>$");

        assertFalse(html.contains("<svg"), "输出不能包含可执行的 <svg 标签");
        Document doc = Jsoup.parseBodyFragment(html);
        assertTrue(doc.select("svg").isEmpty(), "解析后不应存在 svg 元素");
        assertTrue(doc.select("[onload]").isEmpty(), "不应产生 onload 属性");
    }

    @Test
    void shouldEscapeImageAltAttribute() {
        // alt 中的引号 + 伪属性不能逃逸出新的 onerror 属性
        String html = BlogHtmlUtil.toHtml("![x\" onerror=\"alert(1)](https://example.com/a.png)");

        Document doc = Jsoup.parseBodyFragment(html);
        Element img = doc.selectFirst("img");
        assertNotNull(img, "正常图片应保留");
        assertEquals("https://example.com/a.png", img.attr("src"));
        assertFalse(img.hasAttr("onerror"), "alt 逃逸不能产生 onerror 属性");
        assertEquals("x\" onerror=\"alert(1)", img.attr("alt"), "alt 原文本应完整保留在属性值中");
    }

    // ---------- 正常公式：转义后浏览器 textContent 仍是原始公式 ----------

    @Test
    void shouldKeepNormalMathText() {
        String html = BlogHtmlUtil.toHtml("行内 $x^2$ 与块级 $$\\frac{1}{2}$$");

        assertTrue(html.contains("$x^2$"), "行内公式原文应保留在输出文本中");
        assertTrue(html.contains("$$\\frac{1}{2}$$"), "块级公式原文应保留在输出文本中");
        Document doc = Jsoup.parseBodyFragment(html);
        assertTrue(doc.select("script, img, svg").isEmpty(), "正常公式不应产生可执行标签");
        // 浏览器 textContent 还原后仍是原始公式，KaTeX 客户端可正常渲染
        assertTrue(doc.text().contains("$x^2$"));
        assertTrue(doc.text().contains("$$\\frac{1}{2}$$"));
    }

    // ---------- MD-01：水平分割线 ----------

    @Test
    void shouldKeepHorizontalRule() {
        String html = BlogHtmlUtil.toHtml("段落一\n\n---\n\n段落二");

        assertTrue(html.contains("<hr"), "Markdown 的 --- 应渲染为 <hr>");
    }

    // ---------- MD-02：相对链接/锚点/相对图片保留 ----------

    @Test
    void shouldKeepRelativeLinksAndAnchors() {
        String html = BlogHtmlUtil.toHtml("[站内](/blogs/read/1) [锚点](#anchor) ![图](/img/a.png)");

        assertTrue(html.contains("href=\"/blogs/read/1\""), "站内相对链接应保留");
        assertTrue(html.contains("href=\"#anchor\""), "页内锚点应保留");
        assertTrue(html.contains("src=\"/img/a.png\""), "相对图片地址应保留");
    }

    @Test
    void shouldStripJavascriptAndDataProtocols() {
        String link = BlogHtmlUtil.toHtml("[点我](javascript:alert(1))");
        assertFalse(link.toLowerCase().contains("javascript:"), "javascript: 链接应被剥离");

        String img = BlogHtmlUtil.toHtml("![图](data:image/png;base64,AAAA)");
        assertFalse(img.contains("data:"), "data: 图片应被剥离");
    }

    // ---------- UI-03：表格包一层 table-wrapper ----------

    @Test
    void shouldWrapTableInTableWrapper() {
        String markdown = "| 列A | 列B |\n| --- | --- |\n| 1 | 2 |";
        String html = BlogHtmlUtil.toHtml(markdown);

        Document doc = Jsoup.parseBodyFragment(html);
        Element table = doc.selectFirst("table");
        assertNotNull(table, "GFM 表格应正常渲染");
        Element parent = table.parent();
        assertNotNull(parent);
        assertEquals("div", parent.tagName());
        assertTrue(parent.hasClass("table-wrapper"), "表格外层应为 div.table-wrapper");
        assertEquals(1, countOccurrences(html, "table-wrapper"), "table-wrapper 只能包裹一层");
    }

    @Test
    void shouldNotDoubleWrapExistingTableWrapper() {
        String markdown = "<div class=\"table-wrapper\"><table><tr><td>1</td></tr></table></div>";
        String html = BlogHtmlUtil.toHtml(markdown);

        assertEquals(1, countOccurrences(html, "table-wrapper"), "已存在的 wrapper 不应再包裹一层");
    }

    // ---------- FLOW-03：封面图提取 ----------

    @Test
    void shouldExtractHttpsImage() {
        assertEquals("https://cdn.example.com/a.png",
                BlogHtmlUtil.extractFirstImage("封面 ![图](https://cdn.example.com/a.png)"));
        assertEquals("http://cdn.example.com/a.png",
                BlogHtmlUtil.extractFirstImage("![图](http://cdn.example.com/a.png)"));
    }

    @Test
    void shouldReturnNullForRelativeOrBase64Image() {
        assertNull(BlogHtmlUtil.extractFirstImage("![图](/img/a.png)"));
        assertNull(BlogHtmlUtil.extractFirstImage("![图](data:image/png;base64,AAAA)"));
        assertNull(BlogHtmlUtil.extractFirstImage(null));
        assertNull(BlogHtmlUtil.extractFirstImage("没有图片的正文"));
    }

    @Test
    void shouldStripImageTitle() {
        assertEquals("https://x.com/a.png",
                BlogHtmlUtil.extractFirstImage("![图](https://x.com/a.png '封面')"));
        assertEquals("https://x.com/a.png",
                BlogHtmlUtil.extractFirstImage("![图](https://x.com/a.png \"封面\")"));
    }

    @Test
    void shouldIgnoreImagesInsideCodeFence() {
        String markdown = "```markdown\n![图](https://code.example.com/a.png)\n```\n\n"
                + "![真封面](https://real.example.com/a.png)";

        assertEquals("https://real.example.com/a.png", BlogHtmlUtil.extractFirstImage(markdown));
    }

    @Test
    void shouldReturnNullWhenUrlTooLong() {
        String longUrl = "https://example.com/" + "a".repeat(501);
        assertTrue(longUrl.length() > 512);

        assertNull(BlogHtmlUtil.extractFirstImage("![图](" + longUrl + ")"));
    }

    private static int countOccurrences(String text, String target) {
        int count = 0;
        int idx = text.indexOf(target);
        while (idx >= 0) {
            count++;
            idx = text.indexOf(target, idx + target.length());
        }
        return count;
    }
}
