package com.murasame.service.impl;

import com.murasame.service.SanitizeService;
import com.murasame.util.BlogHtmlUtil;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 富文本清洗实现：公告内容按 Markdown 原样存储（sys_announcement.content 注释：支持 Markdown），
 * 因此不能把 Markdown 整体当 HTML 清洗（会破坏 *、#、表格等语法），本项目采用“保留 Markdown、
 * 只治理 raw HTML”的策略：
 *
 * 1. 先掩码 fenced code / inline code，避免误伤代码示例里的 script 标签文本；
 * 2. 移除 HTML 注释；
 * 3. 危险容器标签（script/style/iframe/svg/form 等）连同内容整段删除；
 * 4. 逐个规整剩余 raw HTML 标签：安全内联标签只保留标签名并剥离全部属性（杜绝 on* 与
 *    javascript: 协议），http(s)/mailto 自动链接原样保留，其余标签整段删除（内部文本保留）；
 * 5. 掩码还原；
 * 6. 兜底校验：若清理后仍存在畸形 script/iframe/on* /javascript: 残留，直接抛
 *    IllegalArgumentException（fail-closed），由调用方按写入失败处理。
 *
 * 正常 Markdown（标题/列表/表格/代码块/数学公式/图片链接等）不会被改写。
 */
@Service
public class SanitizeServiceImpl implements SanitizeService {

    // 掩码占位符使用补充私用区字符，正常 Markdown 文本几乎不可能出现，避免与正文冲突
    private static final char MASK_PREFIX = '\uE010';
    private static final char MASK_SUFFIX = '\uE011';

    // 安全内联标签白名单：保留标签名，属性一律剥离
    private static final Set<String> SAFE_TAGS = new HashSet<>(Arrays.asList(
            "a", "b", "strong", "i", "em", "u", "s", "del", "ins", "mark", "kbd", "code",
            "sub", "sup", "br", "hr", "p", "blockquote", "ul", "ol", "li", "pre",
            "h1", "h2", "h3", "h4", "h5", "h6",
            "table", "thead", "tbody", "tfoot", "tr", "th", "td", "caption", "colgroup", "col",
            "div", "span", "figure", "figcaption"));

    // 危险容器标签：连同内部内容一起删除（只删标签会留下 JS 源码文本）
    private static final Pattern DANGEROUS_ELEMENT = Pattern.compile(
            "(?is)<(script|style|iframe|object|embed|applet|frame|frameset|template|noscript|svg|math|form)\\b[^>]*>.*?</\\1\\s*>");

    private static final Pattern HTML_COMMENT = Pattern.compile("(?s)<!--.*?-->");

    // raw HTML 标签（标签名后允许任意非尖括号内容，兼容 <a/href=...> 这类畸形写法）
    private static final Pattern RAW_HTML_TAG = Pattern.compile("</?[A-Za-z][^<>]*>");

    // CommonMark 自动链接：<https://example.com> / <mailto:a@b.com> / <a@b.com>，属正常 Markdown 语法
    private static final Pattern SAFE_AUTOLINK = Pattern.compile("<(?:https?://|mailto:)[^<>\\s]*>");
    private static final Pattern SAFE_EMAIL_AUTOLINK =
            Pattern.compile("<[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}>");

    // 兜底危险特征：在“代码已掩码”的文本上匹配，清理后仍命中则拒绝写入
    private static final Pattern RESIDUAL_DANGER = Pattern.compile(
            "(?i)<(?:script|iframe|object|embed|style|form|svg|math|base|link|meta|template)\\b"
                    + "|\\son[a-z]+\\s*="
                    + "|(?:javascript|vbscript)\\s*:");

    // 需要整体掩码的 Markdown 片段：代码块（三个反引号 / ~~~）与行内代码
    private static final Pattern[] MASK_PATTERNS = {
            Pattern.compile("```[\\s\\S]*?```|~~~[\\s\\S]*?~~~"),
            Pattern.compile("`[^`\\n]+`")
    };

    @Override
    public String toSafeHtml(String markdown) {
        return BlogHtmlUtil.toHtml(markdown);
    }

    @Override
    public String sanitizeStoredMarkdown(String content) {
        if (content == null || content.isEmpty()) {
            return content;
        }
        List<String> maskedSegments = new ArrayList<>();
        String working = maskCodeSegments(content, maskedSegments);

        // 1. HTML 注释整体移除
        working = HTML_COMMENT.matcher(working).replaceAll("");
        // 2. 危险容器连同内容删除
        working = DANGEROUS_ELEMENT.matcher(working).replaceAll("");
        // 3. 剩余 raw HTML 标签逐个规整
        working = normalizeRawHtml(working);

        // 4. 兜底校验放在掩码还原之前，避免把代码示例里的 script 标签误判为危险内容
        if (RESIDUAL_DANGER.matcher(working).find()) {
            throw new IllegalArgumentException("公告内容包含不安全的 HTML 片段，请移除 script/iframe/on* 事件等危险写法后重试");
        }

        // 5. 还原代码片段，正常 Markdown 与代码示例保持原样
        return unmaskCodeSegments(working, maskedSegments);
    }

    // 逐个扫描 raw HTML 标签：安全标签保留标签名、自动链接保留、其余删除
    private static String normalizeRawHtml(String text) {
        Matcher matcher = RAW_HTML_TAG.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            String raw = matcher.group();
            String replacement;
            if (SAFE_AUTOLINK.matcher(raw).matches() || SAFE_EMAIL_AUTOLINK.matcher(raw).matches()) {
                // 自动链接是 Markdown 语法，原样保留
                replacement = raw;
            } else {
                String tagName = extractTagName(raw);
                if (tagName != null && SAFE_TAGS.contains(tagName)) {
                    // 白名单标签：保留标签名，属性全部剥离，on* 事件与 javascript: 协议随之消失
                    boolean closing = raw.startsWith("</");
                    if (closing && ("br".equals(tagName) || "hr".equals(tagName) || "col".equals(tagName))) {
                        replacement = "";
                    } else {
                        replacement = closing ? "</" + tagName + ">" : "<" + tagName + ">";
                    }
                } else {
                    // script/iframe/svg/style/未知标签：删除标签本身，标签之间的普通文本保留
                    replacement = "";
                }
            }
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    // 从 raw 标签串里取出小写标签名，取不到返回 null
    private static String extractTagName(String raw) {
        int start = raw.startsWith("</") ? 2 : 1;
        int end = start;
        while (end < raw.length()) {
            char c = raw.charAt(end);
            if (!Character.isLetterOrDigit(c)) {
                break;
            }
            end++;
        }
        return end > start ? raw.substring(start, end).toLowerCase(Locale.ROOT) : null;
    }

    // 掩码代码块/行内代码；嵌套片段会展开成完整原文保存，避免多级掩码还原时丢失内容
    private static String maskCodeSegments(String content, List<String> maskedSegments) {
        String working = content;
        for (Pattern pattern : MASK_PATTERNS) {
            Matcher matcher = pattern.matcher(working);
            StringBuffer sb = new StringBuffer();
            while (matcher.find()) {
                String placeholder = placeholderOf(maskedSegments.size());
                maskedSegments.add(expandMasked(matcher.group(), maskedSegments));
                matcher.appendReplacement(sb, Matcher.quoteReplacement(placeholder));
            }
            matcher.appendTail(sb);
            working = sb.toString();
        }
        return working;
    }

    // 还原被掩码的代码片段，单遍即可（保存的原文在掩码阶段已展开，不含占位符）
    private static String unmaskCodeSegments(String content, List<String> maskedSegments) {
        String result = content;
        for (int i = 0; i < maskedSegments.size(); i++) {
            result = result.replace(placeholderOf(i), maskedSegments.get(i));
        }
        return result;
    }

    private static String expandMasked(String text, List<String> maskedSegments) {
        String result = text;
        for (int i = 0; i < maskedSegments.size(); i++) {
            result = result.replace(placeholderOf(i), maskedSegments.get(i));
        }
        return result;
    }

    private static String placeholderOf(int index) {
        return String.valueOf(MASK_PREFIX) + index + MASK_SUFFIX;
    }
}
