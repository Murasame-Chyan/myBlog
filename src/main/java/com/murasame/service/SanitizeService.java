package com.murasame.service;

/**
 * 富文本清洗服务：公告等“Markdown 存储 + 前端渲染 HTML”的业务统一走这里。
 * 目前实现基于 BlogHtmlUtil 的 CommonMark + Jsoup 清洗管线。
 */
public interface SanitizeService {

    /** 将 Markdown 渲染为安全的 HTML（复用 BlogHtmlUtil.toHtml，含数学公式保护与 Jsoup 白名单清洗） */
    String toSafeHtml(String markdown);

    /**
     * 清洗“待存储的 Markdown 文本”中的危险 raw HTML：保留正常 Markdown 语法，
     * 只移除/剥离 script、iframe、on* 事件、javascript: 协议等危险写法。
     *
     * @param content 待写入数据库的公告 Markdown 原文，允许为 null
     * @return 清洗后的 Markdown；若发现无法安全清理的畸形危险标签会抛 IllegalArgumentException
     */
    String sanitizeStoredMarkdown(String content);
}
