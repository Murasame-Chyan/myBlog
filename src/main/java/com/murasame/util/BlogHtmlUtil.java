package com.murasame.util;

import org.commonmark.Extension;
import org.commonmark.ext.autolink.AutolinkExtension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.task.list.items.TaskListItemsExtension;
import org.commonmark.node.Code;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.Heading;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.Node;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.Text;
import org.commonmark.node.ThematicBreak;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.safety.Safelist;
import org.jsoup.select.Elements;

import com.murasame.domain.vo.BlogBriefVO;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class BlogHtmlUtil {

	// 配置 CommonMark 扩展
	private static final List<Extension> EXTENSIONS = Arrays.asList(
			TablesExtension.create(),
			StrikethroughExtension.create(),
			TaskListItemsExtension.create(),
			AutolinkExtension.create()
	);

	// 配置 Parser 和 Renderer
	private static final Parser PARSER = Parser.builder()
			.extensions(EXTENSIONS)
			.build();

	private static final HtmlRenderer RENDERER = HtmlRenderer.builder()
			.extensions(EXTENSIONS)
			// Markdown 标准里单个换行只是软换行（渲染成空格），用户在编辑器里按回车换行会看不到效果；
			// 这里把软换行渲染成 <br>，让“回车换行”与直觉一致；空行仍然是分段（<p>），多个空行会合并。
			.softbreak("<br />")
			.build();

	// 扩展的 Safelist，允许更多标签（流程图、时序图、数学公式的容器元素）
	private static final Safelist SAFE = Safelist.relaxed()
			.addTags("input", "del", "ins", "mark", "kbd", "sub", "sup", "hr")
			.addAttributes("input", "type", "checked", "disabled")
			.addAttributes("table", "class")
			.addAttributes("td", "align", "colspan", "rowspan")
			.addAttributes("th", "align", "colspan", "rowspan")
			.addAttributes("img", "width", "height", "style")
			.addAttributes("code", "class")
			.addAttributes("pre", "class")
			.addAttributes("div", "class")
			.addAttributes("span", "class")
			// 保留相对链接与锚点（如 /blogs/read/1、#anchor），javascript:/data: 仍会被协议校验剥离
			.preserveRelativeLinks(true);

	// markdown to clean html（保护数学块 → CommonMark → Jsoup 清洗 → 转义还原数学块 → 表格包裹）
	public static String toHtml(String markdown){
		if (markdown == null || markdown.isEmpty()) {
			return "";
		}
		Map<String, String> mathBlocks = new LinkedHashMap<>();
		String protectedMd = protectMathBlocks(markdown, mathBlocks);
		Node document = PARSER.parse(protectedMd);
		String html = RENDERER.render(document);
		String cleaned = Jsoup.clean(html, SAFE);
		String restored = restoreMathBlocks(cleaned, mathBlocks);
		return wrapTables(restored);
	}

	// 摘要最大长度（按字符计），超出时截断并补中文省略号
	private static final int BRIEF_MAX_LENGTH = 30;

	// 数学公式占位符（$ / $$ / \(...\) / \[...\] 保护后都会变成占位符），摘要中直接丢弃
	private static final Pattern MATH_PLACEHOLDER_PATTERN =
			Pattern.compile("[][A-Za-z]\\d+");

	// 提取博客摘要：解析 Markdown AST 后只收集纯文本，跳过标题/代码/图片/公式/HTML 等节点
	public static String extractBrief(String markdown) {
		if (markdown == null || markdown.isEmpty()) {
			return "";
		}
		// 数学公式先转占位符，避免公式内容混入摘要（占位符随后统一剔除）
		Map<String, String> mathBlocks = new LinkedHashMap<>();
		String protectedMd = protectMathBlocks(markdown, mathBlocks);
		Node document = PARSER.parse(protectedMd);

		StringBuilder sb = new StringBuilder();
		collectBriefText(document, sb);

		// 剔除数学占位符并压缩空白
		String text = MATH_PLACEHOLDER_PATTERN.matcher(sb.toString()).replaceAll(" ");
		text = text.replaceAll("\\s+", " ").trim();
		if (text.length() > BRIEF_MAX_LENGTH) {
			return text.substring(0, BRIEF_MAX_LENGTH).trim() + "…";
		}
		return text;
	}

	// 递归收集摘要纯文本：跳过标题、代码、图片、HTML、分隔线等节点（数学占位符留在 Text 里，稍后统一剔除）
	private static void collectBriefText(Node node, StringBuilder sb) {
		for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
			if (child instanceof Heading || child instanceof FencedCodeBlock || child instanceof IndentedCodeBlock
					|| child instanceof Code || child instanceof Image || child instanceof HtmlBlock
					|| child instanceof HtmlInline || child instanceof ThematicBreak) {
				// 跳过整棵子树，避免摘要以标题标记/代码/公式/图片说明开头
				continue;
			}
			if (child instanceof Text) {
				sb.append(((Text) child).getLiteral()).append(' ');
				continue;
			}
			if (child instanceof SoftLineBreak || child instanceof HardLineBreak) {
				sb.append(' ');
				continue;
			}
			collectBriefText(child, sb);
		}
	}

	// Markdown 图片语法正则：![alt](url)，URL 后可跟 'title' / "title"
	private static final Pattern MARKDOWN_IMG_PATTERN =
			Pattern.compile("!\\[[^\\]]*\\]\\(\\s*([^\\s)]+)(?:\\s+[\"'][^\"']*[\"'])?\\s*\\)");

	// Markdown fenced code block 正则：```...```（提取封面时跳过代码块中的示例图片）
	private static final Pattern CODE_FENCE_PATTERN =
			Pattern.compile("```[\\s\\S]*?```");

	// 封面图 URL 最大长度限制，超长视为非法
	private static final int MAX_COVER_URL_LENGTH = 512;

	// 数学块保护：块级 $$...$$、TeX 块级 \[...\]、TeX 行内 \(...\)，最后是行内 $...$
	private static final Pattern MATH_DISPLAY = Pattern.compile("\\$\\$(.+?)\\$\\$", Pattern.DOTALL);
	private static final Pattern MATH_BRACKET = Pattern.compile(
			Pattern.quote("\\[") + "(.+?)" + Pattern.quote("\\]"), Pattern.DOTALL);
	private static final Pattern MATH_PAREN = Pattern.compile(
			Pattern.quote("\\(") + "(.+?)" + Pattern.quote("\\)"), Pattern.DOTALL);
	private static final Pattern MATH_INLINE = Pattern.compile("(?<!\\$)\\$(?!\\$)(.+?)(?<!\\$)\\$(?!\\$)");

	// 占位符前缀/后缀：D / I 用于 $ 公式，B / P 用于 \[...\]、\(...\) 公式，互不冲突
	private static final String PH_DISPLAY = "D"; // display math placeholder prefix
	private static final String PH_INLINE  = "I"; // inline math placeholder prefix
	private static final String PH_BRACKET = "B"; // \[...\] placeholder prefix
	private static final String PH_PAREN   = "P"; // \(...\) placeholder prefix
	private static final String PH_SUFFIX  = "";   // placeholder suffix

	// 从 Markdown 内容中提取第一张图片 URL，作为封面自动降级方案
	public static String extractFirstImage(String markdown) {
		if (markdown == null || markdown.isEmpty()) {
			return null;
		}
		// 先移除 fenced code block，避免把代码示例里的图片语法当成封面
		String content = CODE_FENCE_PATTERN.matcher(markdown).replaceAll("");
		Matcher m = MARKDOWN_IMG_PATTERN.matcher(content);
		if (!m.find()) {
			return null;
		}
		// group(1) 已去掉 URL 后面可选的 title 部分
		String url = m.group(1).trim();
		// 封面只接受 http(s) 绝对地址，相对路径/base64 等直接返回 null
		if (!url.startsWith("http://") && !url.startsWith("https://")) {
			return null;
		}
		if (url.length() > MAX_COVER_URL_LENGTH) {
			return null;
		}
		return url;
	}

	// 将数学块替换为占位符，避免 CommonMark 将其中的 _ * \ 等字符误解析
	// 依次保护：$$...$$（块级）、\[...\]（TeX 块级）、\(...\)（TeX 行内）、$...$（行内）
	// 返回替换后的文本，并将原始数学文本存入 mathBlocks（key=占位符，value=原始文本含定界符）
	private static String protectMathBlocks(String markdown, Map<String, String> mathBlocks) {
		if (markdown == null || markdown.isEmpty()) {
			return markdown;
		}
		markdown = protectMath(markdown, MATH_DISPLAY, PH_DISPLAY, "$$", "$$", mathBlocks);
		markdown = protectMath(markdown, MATH_BRACKET, PH_BRACKET, "\\[", "\\]", mathBlocks);
		markdown = protectMath(markdown, MATH_PAREN, PH_PAREN, "\\(", "\\)", mathBlocks);
		return protectMath(markdown, MATH_INLINE, PH_INLINE, "$", "$", mathBlocks);
	}

	// 用占位符替换一类数学定界符；保存原文前先展开已存在的占位符，避免嵌套保护时还原丢失内容
	private static String protectMath(String markdown, Pattern pattern, String placeholderPrefix,
									  String openDelimiter, String closeDelimiter,
									  Map<String, String> mathBlocks) {
		Matcher matcher = pattern.matcher(markdown);
		StringBuffer sb = new StringBuffer();
		int idx = 0;
		while (matcher.find()) {
			String ph = placeholderPrefix + idx + PH_SUFFIX;
			String original = openDelimiter + matcher.group(1) + closeDelimiter;
			mathBlocks.put(ph, expandMathPlaceholders(original, mathBlocks));
			matcher.appendReplacement(sb, Matcher.quoteReplacement(ph));
			idx++;
		}
		matcher.appendTail(sb);
		return sb.toString();
	}

	// 展开文本中已存在的数学占位符（mathBlocks 的 value 写入时已展开，单遍即可）
	private static String expandMathPlaceholders(String text, Map<String, String> mathBlocks) {
		String result = text;
		for (Map.Entry<String, String> entry : mathBlocks.entrySet()) {
			result = result.replace(entry.getKey(), entry.getValue());
		}
		return result;
	}

	// 将占位符还原为原始数学文本，用于 KaTeX 客户端渲染
	// 注意：还原发生在 Jsoup 清洗之后，公式文本里可能含用户可控的 <script>/<img onerror> 等标签，
	// 若直接拼回 HTML 会绕过清洗造成 XSS（SEC-01），因此回填前必须先做 HTML 转义。
	// 转义后浏览器 textContent 仍是原始 $...$ 文本，KaTeX 客户端渲染不受影响。
	private static String restoreMathBlocks(String html, Map<String, String> mathBlocks) {
		if (html == null || mathBlocks.isEmpty()) {
			return html;
		}
		String result = html;
		for (Map.Entry<String, String> entry : mathBlocks.entrySet()) {
			result = result.replace(entry.getKey(), escapeHtml(entry.getValue()));
		}
		return result;
	}

	// HTML 文本转义：& < > 双引号 单引号全部转义（& 最先处理，避免已转义内容被二次转义）
	private static String escapeHtml(String text) {
		if (text == null || text.isEmpty()) {
			return text;
		}
		StringBuilder sb = new StringBuilder(text.length() + 16);
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			switch (c) {
				case '&':
					sb.append("&amp;");
					break;
				case '<':
					sb.append("&lt;");
					break;
				case '>':
					sb.append("&gt;");
					break;
				case '"':
					sb.append("&quot;");
					break;
				case '\'':
					sb.append("&#39;");
					break;
				default:
					sb.append(c);
			}
		}
		return sb.toString();
	}

	// 表格外层包裹 table-wrapper，供前端横向滚动（UI-03）；已包裹过的跳过，避免重复嵌套
	private static String wrapTables(String html) {
		if (html == null || html.isEmpty() || !html.contains("<table")) {
			return html;
		}
		Document doc = Jsoup.parseBodyFragment(html);
		// 关闭 prettyPrint，保持输出紧凑，避免给正文插入多余换行
		doc.outputSettings().prettyPrint(false);
		Elements tables = doc.body().select("table");
		for (Element table : tables) {
			Element parent = table.parent();
			if (parent != null && parent.hasClass("table-wrapper")) {
				continue;
			}
			table.wrap("<div class='table-wrapper'></div>");
		}
		return doc.body().html();
	}

	// 批量将 BlogBriefVO 中的 brief 从 Markdown 片段转为纯文本
	public static void processBriefs(List<BlogBriefVO> list) {
		if (list == null) return;
		for (BlogBriefVO vo : list) {
			if (vo.getBrief() != null) {
				vo.setBrief(extractBrief(vo.getBrief()));
			}
		}
	}
}
