/**
 * 博客正文增强 —— readBlog.html 与 readArchive.html 共用
 *
 * 功能：
 *   1. KaTeX 数学公式渲染（auto-render）
 *   2. Mermaid 流程图渲染
 *   3. emoji 短码（:smile: 等）转 Unicode
 *   4. highlight.js 代码语法高亮（本地 static/vendor/highlight，暗/亮主题各一套样式表）
 *   5. 前端目录（TOC）：为 h1~h3 生成稳定 id，标题数 >= 2 时在正文前插入可折叠目录
 *   6. 正文图片点击灯箱：事件委托，复用页面已有的 #coverLightbox / openCoverLightbox
 *
 * 所有第三方库均为可选依赖：CDN 加载失败或某个增强抛错时只跳过该项并 console.warn，
 * 不阻断其它增强，也不阻断评论、点赞等页面后续脚本。
 */
(function () {
    'use strict';

    // emoji 短码表（与原 readBlog 内联脚本保持一致）
    var EMOJI_MAP = {
        'smile':'😊','laughing':'😆','joy':'😂','rofl':'🤣','wink':'😉','grin':'😁',
        'heart_eyes':'😍','kissing_heart':'😘','sweat_smile':'😅','stuck_out_tongue':'😛',
        'sunglasses':'😎','thinking':'🤔','neutral_face':'😐','confused':'😕','worried':'😟',
        'cry':'😢','sob':'😭','angry':'😠','rage':'😡','disappointed':'😞','fearful':'😨',
        'heart':'❤️','broken_heart':'💔','star':'⭐','sparkles':'✨','fire':'🔥',
        '+1':'👍','-1':'👎','clap':'👏','ok_hand':'👌','pray':'🙏','muscle':'💪',
        'rocket':'🚀','tada':'🎉','check':'✅','x':'❌','warning':'⚠️','question':'❓',
        'bulb':'💡','zap':'⚡','coffee':'☕','beer':'🍺','pizza':'🍕','cake':'🎂',
        '100':'💯','arrow_up':'⬆️','arrow_down':'⬇️','arrow_left':'⬅️','arrow_right':'➡️',
        'eyes':'👀','book':'📖','memo':'📝','link':'🔗','lock':'🔒','key':'🔑',
        'sun':'☀️','moon':'🌙','cloud':'☁️','rain':'🌧️','snow':'❄️','umbrella':'☔',
        'cat':'🐱','dog':'🐶','note':'🎵','art':'🎨','camera':'📷','phone':'📱',
        'mail':'📧','calendar':'📅','clock':'🕐','hourglass':'⏳','gift':'🎁',
        'info':'ℹ️','new':'🆕','free':'🆓','up':'🆙','cool':'🆒'
    };

    // TOC 标题选择器与自增 id 序号（h-1、h-2……）
    var HEADING_SELECTOR = 'h1, h2, h3';
    var headingIdSeed = 0;

    function getContents() {
        return document.querySelectorAll('.blog-content');
    }

    function isLightTheme() {
        return document.documentElement.getAttribute('data-theme') === 'light';
    }

    // ---------- 1. KaTeX 数学公式 ----------

    function renderMath(root) {
        if (typeof renderMathInElement !== 'function') return;
        try {
            renderMathInElement(root, {
                delimiters: [
                    {left: '$$', right: '$$', display: true},
                    {left: '$', right: '$', display: false},
                    {left: '\\(', right: '\\)', display: false},
                    {left: '\\[', right: '\\]', display: true}
                ],
                throwOnError: false
            });
        } catch (e) {
            console.warn('KaTeX 渲染失败，已跳过:', e);
        }
    }

    // ---------- 2. Mermaid 流程图 ----------

    // 按需加载：只有正文里真的有 ```mermaid 代码块时才去加载 mermaid（约 3MB）
    // 绝大多数文章不含流程图，避免每个阅读页都白下载一个重型库
    var MERMAID_CDN = 'https://cdn.jsdelivr.net/npm/mermaid@10/dist/mermaid.min.js';
    var mermaidLoading = null;

    function loadMermaid() {
        if (typeof mermaid !== 'undefined') return Promise.resolve();
        if (mermaidLoading) return mermaidLoading;
        mermaidLoading = new Promise(function (resolve, reject) {
            var script = document.createElement("script");
            script.src = MERMAID_CDN;
            script.async = true;
            var timer = setTimeout(function () { reject(new Error("加载超时")); }, 10000);
            script.onload = function () {
                clearTimeout(timer);
                if (typeof mermaid !== 'undefined') resolve();
                else reject(new Error("mermaid 未定义"));
            };
            script.onerror = function () {
                clearTimeout(timer);
                reject(new Error("脚本加载失败"));
            };
            document.head.appendChild(script);
        });
        return mermaidLoading;
    }

    function renderMermaid(root) {
        var codeBlocks = root.querySelectorAll('pre code.language-mermaid');
        if (!codeBlocks.length) return; // 没有流程图：完全不加载 mermaid
        loadMermaid().then(function () {
            try {
                // 先把 Markdown 原生 mermaid 代码块换成 mermaid 容器，再统一渲染
                root.querySelectorAll('pre code.language-mermaid').forEach(function (block) {
                    var pre = block.parentElement;
                    if (!pre || !pre.parentElement) return;
                    var div = document.createElement("div");
                    div.className = "mermaid";
                    div.textContent = block.textContent;
                    pre.parentElement.replaceChild(div, pre);
                });

                mermaid.initialize({
                    startOnLoad: false,
                    // 跟随站点主题，避免亮色页面里出现一块深色流程图
                    theme: isLightTheme() ? 'default' : 'dark'
                });
                var run = mermaid.run();
                // run() 异步执行，异常通过 Promise 抛出，这里补 catch 避免未处理的 rejection
                if (run && typeof run.catch === 'function') {
                    run.catch(function (e) { console.warn('Mermaid 渲染失败，已跳过:', e); });
                }
            } catch (e) {
                console.warn('Mermaid 渲染失败，已跳过:', e);
            }
        }).catch(function (e) {
            console.warn('Mermaid 加载失败，已跳过流程图渲染:', e);
        });
    }

    // ---------- 3. emoji 短码 ----------

    function replaceEmoji(root) {
        try {
            // 文本节点是否位于 pre/code/katex 内部：是则跳过，避免把代码块/公式里的 :smile: 改掉
            function shouldSkip(node) {
                var el = node.parentElement;
                while (el && el !== root) {
                    if (el.tagName === 'PRE' || el.tagName === 'CODE') return true;
                    if (el.classList && (el.classList.contains('katex') || el.classList.contains('katex-display'))) return true;
                    el = el.parentElement;
                }
                return false;
            }

            var walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, {
                acceptNode: function (node) {
                    return shouldSkip(node) ? NodeFilter.FILTER_REJECT : NodeFilter.FILTER_ACCEPT;
                }
            }, false);
            var textNodes = [];
            while (walker.nextNode()) textNodes.push(walker.currentNode);
            textNodes.forEach(function (node) {
                var text = node.textContent;
                var replaced = text.replace(/:([a-zA-Z0-9_+-]+):/g, function (m, name) {
                    return EMOJI_MAP[name] || m;
                });
                if (replaced !== text) node.textContent = replaced;
            });
        } catch (e) {
            console.warn('Emoji 替换失败，已跳过:', e);
        }
    }

    // ---------- 4. 代码语法高亮 ----------

    // 按当前 data-theme 切换 highlight 主题样式表（两套样式表同时引入，只启用其一）
    function applyHighlightTheme() {
        var light = isLightTheme();
        var darkLink = document.getElementById('hljsDarkTheme');
        var lightLink = document.getElementById('hljsLightTheme');
        if (darkLink) darkLink.disabled = light;
        if (lightLink) lightLink.disabled = !light;
    }

    function watchThemeChange() {
        if (typeof MutationObserver !== 'function') return;
        try {
            new MutationObserver(applyHighlightTheme).observe(document.documentElement, {
                attributes: true,
                attributeFilter: ['data-theme']
            });
        } catch (e) {
            console.warn('主题监听失败，代码高亮主题可能不跟随切换:', e);
        }
    }

    function highlightCode(root) {
        if (typeof hljs === 'undefined') return;
        try {
            // 正文里的代码块一般由 Markdown 生成、已做 HTML 转义；关闭该警告避免控制台噪音
            if (typeof hljs.configure === 'function') {
                hljs.configure({ ignoreUnescapedHTML: true });
            }
        } catch (e) {
            console.warn('highlight.js 配置失败，已跳过:', e);
        }
        root.querySelectorAll('pre code').forEach(function (block) {
            // Mermaid 源码由 renderMermaid 处理，不参与语法高亮
            if (block.classList.contains('language-mermaid')) return;
            try {
                hljs.highlightElement(block);
            } catch (e) {
                console.warn('代码高亮失败，已跳过:', e);
            }
        });
    }

    // ---------- 5. 前端目录（TOC） ----------

    function buildToc(root) {
        try {
            var headings = Array.prototype.slice.call(root.querySelectorAll(HEADING_SELECTOR));

            // 先给所有 h1~h3 生成稳定 id（已有 id 的跳过），锚点可长期复用
            headings.forEach(function (heading) {
                if (heading.id) return;
                var id;
                do {
                    headingIdSeed += 1;
                    id = 'h-' + headingIdSeed;
                } while (document.getElementById(id));
                heading.id = id;
            });

            // 标题少于 2 个时不生成目录，避免单标题文章多出一块无效面板
            if (headings.length < 2) return;

            var details = document.createElement('details');
            details.className = 'blog-toc';
            details.open = true;

            var summary = document.createElement('summary');
            summary.className = 'blog-toc-summary';
            summary.textContent = '目录';
            details.appendChild(summary);

            var list = document.createElement('ul');
            list.className = 'blog-toc-list';
            headings.forEach(function (heading) {
                var level = parseInt(heading.tagName.charAt(1), 10);
                var li = document.createElement('li');
                li.className = 'blog-toc-item blog-toc-level-' + level;
                var link = document.createElement('a');
                link.className = 'blog-toc-link';
                link.href = '#' + heading.id;
                var text = (heading.textContent || '').replace(/\s+/g, ' ').trim();
                link.textContent = text || '（无标题）';
                li.appendChild(link);
                list.appendChild(li);
            });
            details.appendChild(list);

            // 点击目录项平滑滚动；保留 href 便于复制锚点
            details.addEventListener('click', function (e) {
                var link = e.target && e.target.closest ? e.target.closest('a.blog-toc-link') : null;
                if (!link) return;
                var id = (link.getAttribute('href') || '').replace(/^#/, '');
                var target = id ? document.getElementById(id) : null;
                if (!target) return;
                e.preventDefault();
                try {
                    target.scrollIntoView({ behavior: 'smooth', block: 'start' });
                } catch (err) {
                    target.scrollIntoView();
                }
                try {
                    if (window.history && window.history.replaceState) {
                        window.history.replaceState(null, '', '#' + id);
                    }
                } catch (err) {
                    // 少数环境（如 file:// 直接打开）禁止 replaceState，忽略即可，滚动已生效
                }
            });

            root.insertBefore(details, root.firstChild);
        } catch (e) {
            console.warn('目录生成失败，已跳过:', e);
        }
    }

    // ---------- 6. 正文图片灯箱（事件委托） ----------

    function openContentImage(src) {
        if (!src) return;
        // 页面提供了封面灯箱函数时直接复用（readBlog / readArchive 各自定义）
        if (typeof window.openCoverLightbox === 'function') {
            window.openCoverLightbox(src);
            return;
        }
        var box = document.getElementById('coverLightbox');
        var img = document.getElementById('coverLightboxImg');
        if (!box || !img) return;
        img.src = src;
        box.classList.add('active');
        document.body.style.overflow = 'hidden';
    }

    // 在每个 .blog-content 容器上做事件委托，不给每张图单独包一层 div
    function bindImageLightbox(root) {
        root.addEventListener('click', function (e) {
            var target = e.target;
            if (!target || !target.closest || !root.contains(target)) return;
            var img = target.closest('img');
            if (!img) return;
            // 链接内的图片保留原跳转行为，不抢点击
            if (img.closest('a')) return;
            e.preventDefault();
            openContentImage(img.currentSrc || img.src);
        });
    }

    // ---------- 初始化 ----------

    function init() {
        applyHighlightTheme();

        getContents().forEach(function (root) {
            // 顺序有讲究：emoji 要在 mermaid 源码还被 pre/code 包裹时处理（文本节点会被跳过），
            // 代码高亮放在最后，避免对已经渲染出来的 Mermaid 图表误操作。
            renderMath(root);
            replaceEmoji(root);
            renderMermaid(root);
            buildToc(root);
            highlightCode(root);
            bindImageLightbox(root);
        });

        watchThemeChange();
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', init);
    } else {
        init();
    }
})();
