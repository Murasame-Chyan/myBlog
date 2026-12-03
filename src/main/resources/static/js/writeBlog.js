// 0. 初始化 Editor.md 编辑器（本地静态资源；失败时降级为纯文本 textarea）
let editor;
// KaTeX 本地化：必须在 editormd 初始化前覆盖静态 URL（editor.md 的 loadKaTeX 会自动拼 .css/.js）
if (typeof editormd === 'function') {
    editormd.katexURL = {
        css: '/vendor/katex/katex.min',
        js: '/vendor/katex/katex.min'
    };
}
var EDITOR_INIT_TIMEOUT = 6000;   // 编辑器初始化超时（毫秒），超时降级
var editorFallbackActive = false;
var editorInitTimer = null;

// 移除加载骨架（编辑器就绪/降级时调用）
function removeEditorLoading() {
    var loading = document.getElementById('wbEditorLoading');
    if (loading && loading.parentNode) {
        loading.parentNode.removeChild(loading);
    }
}

// 编辑器不可用：显示原生 textarea，保证正文仍可输入（草稿/发布走 textarea 路径）
function showEditorFallback() {
    if (editorFallbackActive) return;
    editorFallbackActive = true;
    if (editorInitTimer) {
        clearTimeout(editorInitTimer);
        editorInitTimer = null;
    }
    removeEditorLoading();

    var contentEl = document.getElementById('content');
    if (contentEl) {
        // 编辑器若已部分初始化，先把已有内容同步回 textarea
        if (editor && typeof editor.getMarkdown === 'function') {
            try {
                contentEl.value = editor.getMarkdown();
            } catch (e) {
                // 忽略读取失败，保留 textarea 原内容
            }
        }
        contentEl.style.display = 'block';
    }

    var editormdEl = document.getElementById('editormd');
    if (editormdEl) {
        editormdEl.classList.add('wb-editor-failed');
        // 隐藏 editormd 生成的结构（保留原生 textarea 供输入）
        for (var i = 0; i < editormdEl.children.length; i++) {
            var child = editormdEl.children[i];
            if (child.tagName === 'TEXTAREA') continue;
            child.style.display = 'none';
        }
        // 清掉 editor.md 设置的固定高度，让 textarea 自然撑开
        if (editormdEl.style.height) {
            editormdEl.setAttribute('data-wb-height', editormdEl.style.height);
            editormdEl.style.height = 'auto';
        }
    }

    var note = document.getElementById('editorFallbackNote');
    if (note) note.hidden = false;

    showToast('编辑器加载失败，可用纯文本编辑', 'error');
}

// 编辑器初始化成功：移除骨架；若曾超时降级则恢复富文本编辑
function onEditorReady() {
    removeEditorLoading();
    if (editorInitTimer) {
        clearTimeout(editorInitTimer);
        editorInitTimer = null;
    }
    if (editorFallbackActive) {
        editorFallbackActive = false;
        var contentEl = document.getElementById('content');
        if (contentEl) contentEl.style.display = 'none';
        var note = document.getElementById('editorFallbackNote');
        if (note) note.hidden = true;
        var editormdEl = document.getElementById('editormd');
        if (editormdEl) {
            editormdEl.classList.remove('wb-editor-failed');
            for (var i = 0; i < editormdEl.children.length; i++) {
                var child = editormdEl.children[i];
                if (child.tagName === 'TEXTAREA') continue;
                child.style.display = '';
            }
            var savedHeight = editormdEl.getAttribute('data-wb-height');
            if (savedHeight) {
                editormdEl.style.height = savedHeight;
                editormdEl.removeAttribute('data-wb-height');
            }
        }
        showToast('编辑器已加载完成', 'success');
    }
    // 拦截剪贴板二进制图片粘贴（微信截图/Win+Shift+S/QQ/本地文件）
    // 读图片二进制 → base64 → 插入编辑器（延迟到发布时统一上传 COS）
    initClipboardImagePaste();

    // 弹窗插件预加载 + 600ms 防抖 + 弹窗防溢出守卫（首次点开不再卡顿/不重复弹窗）
    try {
        preloadEditorDialogs();
        initEditorDialogGuards();
    } catch (e) {
        console.error('编辑器弹窗增强初始化失败', e);
    }

    // KaTeX 本地预加载 + 预览内联 $...$ 公式渲染（$$...$$ 由 editor.md 原生处理）
    try {
        preloadKaTeX();
        initInlineMathObserver();
    } catch (e) {
        console.error('KaTeX 初始化失败', e);
    }
}

function initEditor() {
    // JS 资源缺失时直接降级，避免白屏
    if (typeof editormd !== 'function') {
        showEditorFallback();
        return;
    }
    // 6 秒内未完成初始化则降级，保证正文仍可编辑
    editorInitTimer = setTimeout(function() {
        editorInitTimer = null;
        // 注意：editor.cm 已创建但 editor.md 的 onload（loadedDisplay）迟迟不触发时（依赖模块加载卡住/被缓存旧脚本影响），也要降级
        if (!editor || !editor.cm || !editor.state || editor.state.loaded !== true) {
            showEditorFallback();
        }
    }, EDITOR_INIT_TIMEOUT);

    try {
        editor = editormd("editormd", {
            width: "100%",
            height: 600,
            // 本地化运行时资源：lib/ 下动态加载 codemirror/marked/prettify 等
            path: "/vendor/editor.md/lib/",
            placeholder: "输入文字，内容将自动保存",
            syncScrolling: "single",
            saveHTMLToTextarea: true,
            // 写作优先：默认单栏编辑，工具栏可切换预览（避免首屏一分为二）
            watch: false,
            autoFocus: false,
            lineNumbers: false,
            // 工具栏图片按钮保持立即上传（Editor.md 1.5.0 不支持 imageUpload 作为 function callback）
            // 粘贴图片通过 base64 延迟到发布时上传
            imageUpload: true,
            imageFormats: ["jpg", "jpeg", "gif", "png", "webp"],
            imageUploadURL: "/api/upload/image",
            // 固定插件目录，便于预加载路径与 executePlugin 内部缓存 key 完全一致
            pluginPath: "/vendor/editor.md/plugins/",
            toolbarIcons: function() {
                // 修正 editormd 1.5.0 不识别的图标键：strikethrough→del
                // 去掉实测不可用的原生 emoji / search / html-entities（表情改用页面内自研 Unicode 面板）
                return ["undo", "redo", "|",
                        "bold", "del", "italic", "|",
                        "h1", "h2", "h3", "h4", "h5", "h6", "|",
                        "quote", "list-ul", "list-ol", "hr", "|",
                        "table", "link", "image", "code", "code-block", "|",
                        "help", "|",
                        "watch", "preview", "fullscreen"];
            },
            tex: true,
            // 关闭 flow/sequence 图表方言：不加载 raphael/flowchart/sequence/underscore；
            // searchReplace 必须显式 false（editor.md 默认 true，会加载 CodeMirror 搜索弹窗资源）；
            // emoji 默认即 false，不传；保留 tex/help。
            searchReplace: false,
            codeFold: true,
            onload: function() {
                onEditorReady();
            }
        });
    } catch (err) {
        console.error('编辑器初始化失败', err);
        showEditorFallback();
    }
}

// jQuery 可用时走 ready；jQuery 自身加载失败时也要能降级
if (typeof $ === 'function') {
    $(function() {
        initEditor();
    });
} else {
    document.addEventListener('DOMContentLoaded', function() {
        showEditorFallback();
    });
}

// ==================== 编辑器弹窗增强：预加载 / 防抖 / 防溢出 ====================
// editor.md 的弹窗插件是按需加载的，第一次点击会明显卡顿；编辑器就绪后先预加载常用弹窗。
var EDITOR_DIALOG_PLUGINS = [
    { method: 'tableDialog', path: 'table-dialog/table-dialog' },
    { method: 'linkDialog', path: 'link-dialog/link-dialog' },
    { method: 'imageDialog', path: 'image-dialog/image-dialog' },
    { method: 'codeBlockDialog', path: 'code-block-dialog/code-block-dialog' },
    { method: 'helpDialog', path: 'help-dialog/help-dialog' }
];
var DIALOG_CLICK_THROTTLE = 600;   // 同一个弹窗按钮 600ms 内重复点击直接忽略
var DIALOG_ACTIONS = ['table', 'link', 'image', 'code-block', 'help'];
var lastDialogActionAt = {};
var dialogsPreloaded = false;
var dialogGuardsReady = false;
var dialogClampTimer = null;
var dialogClampRunning = false;

// 预加载弹窗插件；路径必须与 editor.md executePlugin 内部缓存的 key 完全一致
function preloadEditorDialogs() {
    if (dialogsPreloaded) return;
    if (typeof editormd === 'undefined' || typeof editormd.loadPlugin !== 'function') return;
    dialogsPreloaded = true;
    if (!editormd.loadPlugins) editormd.loadPlugins = {};
    var pluginBase = (editor && editor.settings && editor.settings.pluginPath) || '/vendor/editor.md/plugins/';
    EDITOR_DIALOG_PLUGINS.forEach(function (item) {
        var fullPath = pluginBase + item.path;
        try {
            editormd.loadPlugin(fullPath, function () {
                if (editor && typeof editor[item.method] === 'function') {
                    editormd.loadPlugins[item.method] = editor[item.method];
                }
            });
        } catch (e) {
            console.error('弹窗插件预加载失败：' + item.path, e);
        }
    });
}

// 找到已存在（含隐藏）的链接弹窗：link-dialog 插件没有给 createDialog 传 name，
// 每次点击都会新建实例；这里复用第一个实例，避免同类弹窗叠加/隐藏实例累积。
function findExistingLinkDialog() {
    var dialogs = document.querySelectorAll('#editormd .editormd-dialog');
    for (var i = 0; i < dialogs.length; i++) {
        if (dialogs[i].querySelector('[data-url]')) return dialogs[i];
    }
    return null;
}

// 复用已有链接弹窗：重置输入并显示（替代插件自己的“找不到就新建”分支）
function reuseLinkDialog(dialog) {
    var urlInput = dialog.querySelector('[data-url]');
    var titleInput = dialog.querySelector('[data-title]');
    if (urlInput) urlInput.value = 'http://';
    if (titleInput) titleInput.value = (editor && editor.cm ? editor.cm.getSelection() : '');
    if (typeof dialog.lockScreen === 'function') dialog.lockScreen(true);
    if (typeof dialog.showMask === 'function') dialog.showMask();
    dialog.style.display = 'block';
    if (typeof dialog.show === 'function') dialog.show();
}

// 工具栏弹窗按钮 600ms 防抖（capture 阶段拦截，先于 editor.md 自己的点击处理）
function initEditorDialogGuards() {
    if (dialogGuardsReady) return;
    dialogGuardsReady = true;
    document.addEventListener('click', function (e) {
        var link = e.target && e.target.closest ? e.target.closest('#editormd .editormd-toolbar a') : null;
        if (!link) return;
        var icon = link.querySelector('i[name]');
        if (!icon) return;
        var action = icon.getAttribute('name');
        if (DIALOG_ACTIONS.indexOf(action) === -1) return;
        var now = Date.now();
        if (lastDialogActionAt[action] && now - lastDialogActionAt[action] < DIALOG_CLICK_THROTTLE) {
            e.preventDefault();
            e.stopImmediatePropagation();
            return;
        }
        // editor.md 的 link-dialog 插件没有给 createDialog 传 name，重复点击会新建实例；
        // 这里复用已有链接弹窗，保证同类弹窗始终只有一个。其它插件内部会复用，无需处理。
        if (action === 'link') {
            var existingLinkDialog = findExistingLinkDialog();
            if (existingLinkDialog) {
                e.preventDefault();
                e.stopImmediatePropagation();
                reuseLinkDialog(existingLinkDialog);
                lastDialogActionAt[action] = now;
                scheduleDialogClamp();
                return;
            }
        }
        lastDialogActionAt[action] = now;
        scheduleDialogClamp();
    }, true);

    initDialogViewportObserver();
    window.addEventListener('resize', function () {
        resetDialogViewportPosition();
        scheduleDialogClamp();
    });
}

// 窗口尺寸变化后让弹窗重新按视口居中（清掉居中标记，clamp 会重新计算）
function resetDialogViewportPosition() {
    var dialogs = document.querySelectorAll('#editormd .editormd-dialog');
    for (var i = 0; i < dialogs.length; i++) {
        dialogs[i].removeAttribute('data-wb-positioned');
    }
}

function scheduleDialogClamp() {
    if (dialogClampTimer) return;
    dialogClampTimer = setTimeout(function () {
        dialogClampTimer = null;
        clampEditorDialogs();
    }, 60);
}

// 找到 fixed 元素的包含块（卡片上的 backdrop-filter 会让 fixed 相对卡片定位，而不是视口）
function getDialogContainingBlock(el) {
    var node = el.parentElement;
    while (node && node !== document.documentElement) {
        var cs = getComputedStyle(node);
        if ((cs.transform && cs.transform !== 'none') ||
            (cs.filter && cs.filter !== 'none') ||
            (cs.backdropFilter && cs.backdropFilter !== 'none') ||
            (cs.webkitBackdropFilter && cs.webkitBackdropFilter !== 'none') ||
            (cs.perspective && cs.perspective !== 'none') ||
            (cs.contain && cs.contain !== 'none')) {
            return node;
        }
        node = node.parentElement;
    }
    return null;
}

// 把 fixed 定位的 editor.md 弹窗限制在视口内（四周至少 16px），首次打开按视口居中，不影响原有拖动
function clampEditorDialogs() {
    if (dialogClampRunning) return;
    var dialogs = document.querySelectorAll('#editormd .editormd-dialog');
    if (!dialogs.length) return;
    var margin = 16;
    var vw = window.innerWidth;
    var vh = window.innerHeight;
    dialogClampRunning = true;
    try {
        for (var i = 0; i < dialogs.length; i++) {
            var dialog = dialogs[i];
            if (dialog.style.display === 'none') continue;
            var rect = dialog.getBoundingClientRect();
            if (!rect.width || !rect.height) continue;

            var containingBlock = getDialogContainingBlock(dialog);
            var originLeft = 0;
            var originTop = 0;
            if (containingBlock) {
                var cbRect = containingBlock.getBoundingClientRect();
                originLeft = cbRect.left + (containingBlock.clientLeft || 0);
                originTop = cbRect.top + (containingBlock.clientTop || 0);
            }

            var targetLeft = rect.left;
            var targetTop = rect.top;
            if (!dialog.getAttribute('data-wb-positioned')) {
                // 首次出现（或窗口 resize 后）按视口居中
                targetLeft = (vw - rect.width) / 2;
                targetTop = (vh - rect.height) / 2;
                dialog.setAttribute('data-wb-positioned', '1');
            }

            var maxLeft = Math.max(margin, vw - margin - rect.width);
            var maxTop = Math.max(margin, vh - margin - rect.height);
            targetLeft = Math.min(Math.max(targetLeft, margin), maxLeft);
            targetTop = Math.min(Math.max(targetTop, margin), maxTop);

            var styleLeft = targetLeft - originLeft;
            var styleTop = targetTop - originTop;
            if (Math.abs(rect.left - targetLeft) > 0.5) dialog.style.left = Math.round(styleLeft) + 'px';
            if (Math.abs(rect.top - targetTop) > 0.5) dialog.style.top = Math.round(styleTop) + 'px';
        }
    } finally {
        dialogClampRunning = false;
    }
}

// 监听弹窗创建/显示/拖动（只关心 .editormd-dialog 相关的 DOM 变化，避免 CodeMirror 高频 mutation 拖慢页面）
function initDialogViewportObserver() {
    var root = document.getElementById('editormd');
    if (!root) return;
    if (window.MutationObserver) {
        var observer = new MutationObserver(function (records) {
            for (var i = 0; i < records.length; i++) {
                var target = records[i].target;
                if (target && target.closest && target.closest('.editormd-dialog')) {
                    scheduleDialogClamp();
                    return;
                }
                var added = records[i].addedNodes;
                for (var j = 0; added && j < added.length; j++) {
                    var node = added[j];
                    if (node.nodeType !== 1) continue;
                    if ((node.classList && node.classList.contains('editormd-dialog')) ||
                        (node.querySelector && node.querySelector('.editormd-dialog'))) {
                        scheduleDialogClamp();
                        return;
                    }
                }
            }
        });
        observer.observe(root, { childList: true, subtree: true, attributes: true, attributeFilter: ['style'] });
    }
    scheduleDialogClamp();
}

// ==================== KaTeX 本地化 + 预览内联公式渲染 ====================
// editor.md 只原生处理 $$...$$（会渲染成 .editormd-tex），这里补充 $...$ 行内公式；
// 所有 KaTeX 资源均来自 /vendor/katex/（无 cdnjs 请求）。
var KATEX_BASE = '/vendor/katex/katex.min';
var katexPreloadState = 0;   // 0 未加载 / 1 加载中 / 2 已就绪
var katexWaiters = [];
var inlineMathObserver = null;
var inlineMathTimer = null;
var inlineMathRunning = false;
// 行内公式：起始 $ 后不能是空白、结束 $ 前不能是空白，避免把普通美元金额误判成公式
var INLINE_MATH_RE = /\$(?=\S)([^$\n]*?\S)\$/g;

function preloadKaTeX() {
    if (window.katex && typeof window.katex.render === 'function') {
        markKaTeXReady();
        return;
    }
    if (katexPreloadState === 1) return;
    if (typeof editormd === 'undefined' || typeof editormd.loadScript !== 'function') return;
    katexPreloadState = 1;
    editormd.loadCSS(KATEX_BASE);
    editormd.loadScript(KATEX_BASE, function () {
        katexPreloadState = 2;
        markKaTeXReady();
    });
}

function markKaTeXReady() {
    katexPreloadState = 2;
    if (window.katex && typeof window.katex.render === 'function' && typeof editormd !== 'undefined') {
        editormd.$katex = window.katex;
        // 标记已加载，editor.md 渲染 $$ 公式时不再走它自带的 CDN loadKaTeX
        editormd.kaTeXLoaded = true;
    }
    var waiters = katexWaiters;
    katexWaiters = [];
    waiters.forEach(function (fn) {
        try { fn(); } catch (e) { /* 单个等待者失败不影响其它 */ }
    });
}

function ensureKaTeX(callback) {
    var done = false;
    var once = function () {
        if (done) return;
        done = true;
        callback();
    };
    if (window.katex && typeof window.katex.render === 'function') {
        once();
        return;
    }
    katexWaiters.push(once);
    preloadKaTeX();
    var retries = 0;
    (function wait() {
        if (window.katex && typeof window.katex.render === 'function') {
            once();
            return;
        }
        if (retries++ >= 50) return;   // 最多等 5s，避免无限轮询
        setTimeout(wait, 100);
    })();
}

function getPreviewDom() {
    if (!editor || !editor.previewContainer) return null;
    return editor.previewContainer[0] || null;
}

function scheduleInlineMathRender() {
    if (editorFallbackActive) return;
    if (inlineMathTimer) return;
    inlineMathTimer = setTimeout(function () {
        inlineMathTimer = null;
        renderInlineMathInPreview();
    }, 80);
}

function renderInlineMathInPreview() {
    if (inlineMathRunning || editorFallbackActive) return;
    var container = getPreviewDom();
    if (!container) return;
    ensureKaTeX(function () {
        if (!window.katex || typeof window.katex.render !== 'function' || !container) return;
        inlineMathRunning = true;
        try {
            var walker = document.createTreeWalker(container, NodeFilter.SHOW_TEXT, {
                acceptNode: function (node) {
                    if (!node.nodeValue || node.nodeValue.indexOf('$') === -1) return NodeFilter.FILTER_REJECT;
                    var parent = node.parentElement;
                    if (!parent) return NodeFilter.FILTER_REJECT;
                    if (parent.closest('code, pre, .katex, .editormd-tex, script, style, textarea, .markdown-toc, .wb-inline-math')) {
                        return NodeFilter.FILTER_REJECT;
                    }
                    return NodeFilter.FILTER_ACCEPT;
                }
            });
            var textNodes = [];
            var node;
            while ((node = walker.nextNode())) textNodes.push(node);
            textNodes.forEach(function (textNode) {
                renderInlineMathTextNode(textNode);
            });
        } finally {
            inlineMathRunning = false;
        }
    });
}

// 把单个文本节点里的 $...$ 替换为 KaTeX 渲染结果
function renderInlineMathTextNode(node) {
    var text = node.nodeValue;
    if (!text || text.indexOf('$') === -1) return;
    INLINE_MATH_RE.lastIndex = 0;
    if (!INLINE_MATH_RE.test(text)) return;
    INLINE_MATH_RE.lastIndex = 0;
    var frag = document.createDocumentFragment();
    var lastIndex = 0;
    var match;
    while ((match = INLINE_MATH_RE.exec(text)) !== null) {
        if (match.index > lastIndex) {
            frag.appendChild(document.createTextNode(text.slice(lastIndex, match.index)));
        }
        var mathSpan = document.createElement('span');
        mathSpan.className = 'wb-inline-math';
        try {
            window.katex.render(match[1], mathSpan, { throwOnError: false, displayMode: false, strict: false });
        } catch (e) {
            mathSpan.textContent = match[0];
        }
        frag.appendChild(mathSpan);
        lastIndex = match.index + match[0].length;
    }
    if (lastIndex < text.length) {
        frag.appendChild(document.createTextNode(text.slice(lastIndex)));
    }
    if (node.parentNode) node.parentNode.replaceChild(frag, node);
}

function initInlineMathObserver() {
    var container = getPreviewDom();
    if (!container) return;
    if (inlineMathObserver) inlineMathObserver.disconnect();
    if (window.MutationObserver) {
        inlineMathObserver = new MutationObserver(function () {
            if (inlineMathRunning) return;
            scheduleInlineMathRender();
        });
        inlineMathObserver.observe(container, { childList: true, subtree: true, characterData: true });
    }
    scheduleInlineMathRender();
}

// ==================== 自研 Unicode 表情面板（无外部 CDN） ====================
// 数据结构：{ char: Unicode 字符, code: 码点/自定义标识, img: null|图片URL }
// 以后扩展自定义表情图片：加入数组并填 img（如 '/images/emoji/custom-1.png'）即可，面板优先渲染图片。
var WB_EMOJI_LIST = [
    { char: '😀', code: '1F600', img: null }, { char: '😄', code: '1F604', img: null },
    { char: '😁', code: '1F601', img: null }, { char: '😂', code: '1F602', img: null },
    { char: '🤣', code: '1F923', img: null }, { char: '😊', code: '1F60A', img: null },
    { char: '😍', code: '1F60D', img: null }, { char: '😘', code: '1F618', img: null },
    { char: '😎', code: '1F60E', img: null }, { char: '🤔', code: '1F914', img: null },
    { char: '😅', code: '1F605', img: null }, { char: '😭', code: '1F62D', img: null },
    { char: '😡', code: '1F621', img: null }, { char: '🥳', code: '1F973', img: null },
    { char: '😴', code: '1F634', img: null }, { char: '🤯', code: '1F92F', img: null },
    { char: '🙃', code: '1F643', img: null }, { char: '😇', code: '1F607', img: null },
    { char: '👍', code: '1F44D', img: null }, { char: '👎', code: '1F44E', img: null },
    { char: '👏', code: '1F44F', img: null }, { char: '🙏', code: '1F64F', img: null },
    { char: '💪', code: '1F4AA', img: null }, { char: '🤝', code: '1F91D', img: null },
    { char: '✌️', code: '270C', img: null }, { char: '👌', code: '1F44C', img: null },
    { char: '🤞', code: '1F91E', img: null }, { char: '🙌', code: '1F64C', img: null },
    { char: '❤️', code: '2764', img: null }, { char: '💔', code: '1F494', img: null },
    { char: '💯', code: '1F4AF', img: null }, { char: '🔥', code: '1F525', img: null },
    { char: '✨', code: '2728', img: null }, { char: '🎉', code: '1F389', img: null },
    { char: '🎊', code: '1F38A', img: null }, { char: '⭐', code: '2B50', img: null },
    { char: '🌟', code: '1F31F', img: null }, { char: '⚡', code: '26A1', img: null },
    { char: '🚀', code: '1F680', img: null }, { char: '💡', code: '1F4A1', img: null },
    { char: '📌', code: '1F4CC', img: null }, { char: '📝', code: '1F4DD', img: null },
    { char: '💻', code: '1F4BB', img: null }, { char: '📱', code: '1F4F1', img: null },
    { char: '🛠️', code: '1F6E0', img: null }, { char: '🔧', code: '1F527', img: null },
    { char: '⚙️', code: '2699', img: null }, { char: '🔍', code: '1F50D', img: null },
    { char: '✅', code: '2705', img: null }, { char: '❌', code: '274C', img: null },
    { char: '⚠️', code: '26A0', img: null }, { char: '❓', code: '2753', img: null },
    { char: '❗', code: '2757', img: null }, { char: '💬', code: '1F4AC', img: null },
    { char: '📢', code: '1F4E2', img: null }, { char: '🎯', code: '1F3AF', img: null },
    { char: '🏆', code: '1F3C6', img: null }, { char: '🥇', code: '1F947', img: null },
    { char: '☕', code: '2615', img: null }, { char: '🍵', code: '1F375', img: null },
    { char: '🍺', code: '1F37A', img: null }, { char: '🍕', code: '1F355', img: null },
    { char: '🍎', code: '1F34E', img: null }, { char: '🌙', code: '1F319', img: null },
    { char: '☀️', code: '2600', img: null }, { char: '☁️', code: '2601', img: null },
    { char: '🌧️', code: '1F327', img: null }, { char: '❄️', code: '2744', img: null },
    { char: '🎵', code: '1F3B5', img: null }, { char: '🎮', code: '1F3AE', img: null },
    { char: '📷', code: '1F4F7', img: null }, { char: '🎨', code: '1F3A8', img: null },
    { char: '📚', code: '1F4DA', img: null }, { char: '⏰', code: '23F0', img: null },
    { char: '💤', code: '1F4A4', img: null }, { char: '👋', code: '1F44B', img: null },
    { char: '🤗', code: '1F917', img: null }, { char: '🫶', code: '1FAF6', img: null }
];
var emojiPanelOpen = false;

function renderEmojiPanel() {
    var grid = document.getElementById('wbEmojiGrid');
    if (!grid) return;
    grid.textContent = '';
    WB_EMOJI_LIST.forEach(function (item) {
        var btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'wb-emoji-item';
        btn.title = item.code || '';
        btn.setAttribute('aria-label', item.code || 'emoji');
        if (item.img) {
            var img = document.createElement('img');
            img.src = item.img;
            img.alt = item.char || '';
            img.loading = 'lazy';
            btn.appendChild(img);
        } else {
            btn.textContent = item.char;
        }
        btn.addEventListener('click', function (e) {
            e.preventDefault();
            e.stopPropagation();
            insertEmojiAtCursor(item.char || '');
        });
        grid.appendChild(btn);
    });
}

// 插入到 CodeMirror 光标处；编辑器降级时插入 textarea 光标处
function insertEmojiAtCursor(char) {
    if (!char) return;
    if (!editorFallbackActive && editor && editor.cm && typeof editor.cm.replaceSelection === 'function') {
        editor.cm.replaceSelection(char);
        editor.cm.focus();
        return;
    }
    var textarea = document.getElementById('content');
    if (!textarea) return;
    var start = typeof textarea.selectionStart === 'number' ? textarea.selectionStart : textarea.value.length;
    var end = typeof textarea.selectionEnd === 'number' ? textarea.selectionEnd : start;
    textarea.value = textarea.value.slice(0, start) + char + textarea.value.slice(end);
    var pos = start + char.length;
    try { textarea.setSelectionRange(pos, pos); } catch (e) { /* 忽略 */ }
    textarea.focus();
    textarea.dispatchEvent(new Event('input', { bubbles: true }));
}

function setEmojiPanelOpen(open) {
    var panel = document.getElementById('wbEmojiPanel');
    var btn = document.getElementById('wbEmojiBtn');
    if (!panel || !btn) return;
    emojiPanelOpen = !!open;
    panel.hidden = !emojiPanelOpen;
    btn.setAttribute('aria-expanded', emojiPanelOpen ? 'true' : 'false');
    btn.classList.toggle('is-active', emojiPanelOpen);
}

function initEmojiPanel() {
    var btn = document.getElementById('wbEmojiBtn');
    var panel = document.getElementById('wbEmojiPanel');
    if (!btn || !panel) return;
    renderEmojiPanel();
    btn.addEventListener('click', function (e) {
        e.preventDefault();
        e.stopPropagation();
        setEmojiPanelOpen(!emojiPanelOpen);
    });
    // 点面板外部关闭
    document.addEventListener('click', function (e) {
        if (!emojiPanelOpen) return;
        var target = e.target;
        if (panel.contains(target) || btn.contains(target)) return;
        setEmojiPanelOpen(false);
    });
    // Esc 关闭
    document.addEventListener('keydown', function (e) {
        if (e.key === 'Escape' && emojiPanelOpen) {
            setEmojiPanelOpen(false);
            btn.focus();
        }
    });
    // 窗口尺寸变化时关闭面板，避免定位错位
    window.addEventListener('resize', function () {
        if (emojiPanelOpen) setEmojiPanelOpen(false);
    });
}

// ==================== 全局常量与页面状态 ====================
// 图片大小上限统一 5MB（与后端 /api/upload/base64 的单张解码限制保持一致）
var MAX_IMAGE_MB = 5;
var MAX_IMAGE_SIZE = MAX_IMAGE_MB * 1024 * 1024;
// 标签名长度上限
var TAG_NAME_MAX = 64;
// 合法标签名：字母、数字、中文、空格与 . _ + # -（与后端 TagServiceImpl 的校验保持一致）
// 引号、尖括号、反斜杠等字符一律拒绝，避免标签名被拼进 HTML/属性
var TAG_NAME_PATTERN = /^[\p{L}\p{N} ._+#-]+$/u;
var MAX_TAGS = 10;

// 单次发布最多处理的 base64 图片数量
var MAX_BASE64_IMAGES = 50;
// 匹配 Markdown 语法的 base64 图片
var BASE64_IMG_RE = /!\[([^\]]*)\]\((data:image\/(?:png|jpe?g|gif|webp);base64,[A-Za-z0-9+/=]+)\)/gi;

// 草稿 key：新稿 blog_draft_new，编辑稿 blog_draft_edit_<blogId>，避免新稿/编辑稿互相覆盖
var DRAFT_KEY_PREFIX = 'blog_draft';
// 旧版本单一草稿 key，仅用于兼容读取（升级后旧草稿不丢）
var LEGACY_DRAFT_KEY = 'blog_draft';
// 输入后约 5s 自动保存一次草稿（节流）
var DRAFT_SAVE_INTERVAL = 5000;

// 标签选择状态：{ id: null|number, name: string }
let selectedTags = [];
let tagSearchTimer = null;
// 下拉框中“创建新标签”的候选名称
let pendingNewTagName = '';

// 待上传封面 base64（选文件时暂存，发布时上传 COS）
var _pendingCoverBase64 = null;

// 提交/发布状态
var isSubmitting = false;     // 防重复提交锁
var isPublished = false;      // 已成功发布（等待跳转，期间不再允许提交）

// 草稿自动保存状态
var draftDirty = false;           // 是否有尚未写入 localStorage 的修改
var draftSaveTimer = null;        // 自动保存节流定时器
var draftQuotaWarned = false;     // 存储空间不足的提示只弹一次
var isApplyingDraft = false;      // 正在恢复草稿（期间忽略编辑器 change 事件）
var editorDraftBindRetries = 0;

// 发布进度遮罩的隐藏定时器
var publishOverlayTimer = null;
var publishBtnOriginalLabel = null;

// ==================== 通用工具 ====================
// 当前编辑的博客 id：新建为 0
function getEditingBlogId() {
    var el = document.getElementById('getBlogId');
    if (!el) return 0;
    var id = parseInt(el.value, 10);
    return isNaN(id) || id < 0 ? 0 : id;
}

// 服务端回填的标签列表（防止模板未渲染时取到 undefined）
function getKnownTags() {
    return (typeof allTags !== 'undefined' && Array.isArray(allTags)) ? allTags : [];
}

// 编辑模式下服务端回填的已选标签 id
function getPreSelectedTagIds() {
    return (typeof preSelectedTagIds !== 'undefined' && Array.isArray(preSelectedTagIds)) ? preSelectedTagIds : [];
}

// 校验标签名：合法返回 null，否则返回具体原因
function validateTagName(name) {
    if (!name) return '标签名不能为空';
    if (name.length > TAG_NAME_MAX) return '标签名不能超过 ' + TAG_NAME_MAX + ' 个字符';
    if (!TAG_NAME_PATTERN.test(name)) return '标签名仅支持字母、数字、中文、空格及 . _ + # -';
    return null;
}

// 估算 base64 dataURL 解码后的字节数（用于上传前的 5MB 预检）
function estimateBase64Bytes(dataUrl) {
    if (!dataUrl) return 0;
    var comma = dataUrl.indexOf(',');
    var base64 = comma >= 0 ? dataUrl.slice(comma + 1) : dataUrl;
    var padding = 0;
    if (base64.slice(-2) === '==') padding = 2;
    else if (base64.slice(-1) === '=') padding = 1;
    return Math.floor(base64.length * 3 / 4) - padding;
}

// 草稿保存时间展示
function formatDraftTime(ts) {
    if (!ts) return '';
    try {
        var d = new Date(ts);
        if (isNaN(d.getTime())) return '';
        return d.toLocaleString('zh-CN', { hour12: false });
    } catch (e) {
        return '';
    }
}

// ---- 剪贴板二进制图片粘贴（微信截图 / Win+Shift+S / QQ / 本地文件） ----
// 这类粘贴的剪贴板里是 image/png Blob，不是文本，CodeMirror 无法处理，需手动拦截
function initClipboardImagePaste() {
    if (!editor || !editor.cm) {
        setTimeout(initClipboardImagePaste, 200);
        return;
    }
    var cm = editor.cm;
    var wrapper = cm.getWrapperElement();
    if (!wrapper) {
        setTimeout(initClipboardImagePaste, 200);
        return;
    }

    wrapper.addEventListener('paste', function(e) {
        var clipboardData = (e.clipboardData || window.clipboardData);
        if (!clipboardData) return;

        // 检查是否有二进制图片数据
        var items = clipboardData.items;
        if (!items) return;

        var imageBlob = null;
        for (var i = 0; i < items.length; i++) {
            if (items[i].type && items[i].type.indexOf('image/') === 0) {
                imageBlob = items[i].getAsFile();
                break;
            }
        }
        if (!imageBlob) return; // 无二进制图片，走正常文本粘贴

        // 拦截：阻止 CodeMirror 收到空文本
        e.preventDefault();
        e.stopPropagation();

        // 限制图片大小（单张 5MB，与后端 base64 接口一致）
        if (imageBlob.size > MAX_IMAGE_SIZE) {
            showToast('图片大小不能超过 ' + MAX_IMAGE_MB + 'MB，请压缩后重试', 'error');
            return;
        }

        var reader = new FileReader();
        reader.onload = function(ev) {
            var dataUrl = ev.target.result;
            var imgMd = '![' + (imageBlob.name || 'image') + '](' + dataUrl + ')';
            cm.replaceSelection(imgMd);
        };
        reader.readAsDataURL(imageBlob);
    });
}

// ---- 延迟上传：base64 图片处理（发布时批量上传 COS） ----
// 编辑阶段不上传，仅在发布时批量处理

// 扫描全文，返回去重后的 [{fullMatch, altText, dataUrl}]
function collectBase64Images(markdown) {
    var matches = [];
    var match;
    BASE64_IMG_RE.lastIndex = 0;
    while ((match = BASE64_IMG_RE.exec(markdown)) !== null) {
        if (!matches.some(function(m) { return m.dataUrl === match[2]; })) {
            matches.push({ fullMatch: match[0], altText: match[1], dataUrl: match[2] });
        }
        if (matches.length >= MAX_BASE64_IMAGES) break;
    }
    return matches;
}

// ---- 发布进度弹窗 ----
function showPublishOverlay(text) {
    var overlay = document.getElementById('publishOverlay');
    if (!overlay) return;
    if (publishOverlayTimer) {
        clearTimeout(publishOverlayTimer);
        publishOverlayTimer = null;
    }
    var textEl = document.getElementById('publishProgressText');
    if (textEl && text) textEl.textContent = text;
    overlay.classList.remove('fading');
    overlay.classList.add('active');
}

function updatePublishProgress(current, total) {
    var textEl = document.getElementById('publishProgressText');
    if (textEl) textEl.textContent = '正在上传图片（' + current + '/' + total + '）...';
}

function hidePublishOverlay() {
    var overlay = document.getElementById('publishOverlay');
    if (!overlay) return;
    overlay.classList.add('fading');
    if (publishOverlayTimer) clearTimeout(publishOverlayTimer);
    publishOverlayTimer = setTimeout(function() {
        publishOverlayTimer = null;
        overlay.classList.remove('active', 'fading');
    }, 200);
}

// 上传单张 base64 到 COS，返回 { url, error }
async function uploadSingleBase64(dataUrl) {
    try {
        var res = await authFetch('/api/upload/base64', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ dataUrl: dataUrl })
        });
        var json = await res.json();
        if (json && json.url && (json.success === 1 || json.code === 200)) {
            return { url: json.url, error: null };
        }
        var message = (json && (json.message || json.msg)) || ('HTTP ' + res.status);
        return { url: null, error: message };
    } catch (err) {
        return { url: null, error: '网络错误' };
    }
}

// 批量上传，串行；每张完成后调用 onProgress(i, total)
async function uploadBase64Batch(matches, onProgress) {
    var urlMap = {};
    var failed = [];
    var total = matches.length;
    for (var i = 0; i < total; i++) {
        if (onProgress) onProgress(i + 1, total);
        var result = await uploadSingleBase64(matches[i].dataUrl);
        if (result.url) {
            urlMap[matches[i].dataUrl] = result.url;
        } else {
            failed.push({ dataUrl: matches[i].dataUrl, error: result.error });
        }
    }
    return { urlMap: urlMap, failed: failed };
}

// 用 split/join 将全文中的 base64 URL 替换为 COS URL
function replaceBase64InMarkdown(markdown, urlMap) {
    var text = markdown;
    Object.keys(urlMap).forEach(function(b64) {
        text = text.split(b64).join(urlMap[b64]);
    });
    return text;
}

// ==================== 标签选择器（全部使用 DOM API 渲染，杜绝属性注入） ====================
function buildTagPoolChip(tag) {
    var chip = document.createElement('span');
    chip.className = 'tag-pool-chip';
    chip.textContent = tag.tagName;
    chip.addEventListener('click', function() {
        selectTag(tag.id, tag.tagName);
    });
    return chip;
}

function buildTagDropdownItem(tag) {
    var item = document.createElement('div');
    item.className = 'tag-dropdown-item';
    item.textContent = tag.tagName;
    item.addEventListener('click', function() {
        selectTag(tag.id, tag.tagName);
    });
    return item;
}

// 初始化：渲染标签池 + 回填编辑模式下的已选标签
function initTags() {
    selectedTags = [];
    getPreSelectedTagIds().forEach(function(tagId) {
        var found = getKnownTags().find(function(t) { return t.id === tagId; });
        if (!found) return;
        if (selectedTags.some(function(s) { return s.id === found.id; })) return;
        selectedTags.push({ id: found.id, name: found.tagName });
    });
    renderTagPool();
    renderSelectedChips();
}

function renderTagPool() {
    var pool = document.getElementById('tagPool');
    if (!pool) return;
    pool.textContent = '';

    var available = getKnownTags().filter(function(t) {
        return !selectedTags.some(function(s) { return s.id === t.id; });
    });

    if (available.length === 0) {
        var empty = document.createElement('span');
        empty.className = 'tag-pool-empty';
        empty.textContent = '暂无可用标签，请搜索创建';
        pool.appendChild(empty);
        return;
    }

    available.slice(0, 10).forEach(function(t) {
        pool.appendChild(buildTagPoolChip(t));
    });

    var hidden = available.length - Math.min(available.length, 10);
    if (hidden > 0) {
        var more = document.createElement('span');
        more.className = 'tag-pool-more';
        more.textContent = '+' + hidden + ' 更多';
        pool.appendChild(more);
    }
}

// 选中/取消选中一个已有标签（toggle 行为）
function selectTag(tagId, tagName) {
    if (tagId === null || tagId === undefined) return;
    var idx = selectedTags.findIndex(function(s) { return s.id === tagId; });
    if (idx !== -1) {
        selectedTags.splice(idx, 1);
        renderTagPool();
        renderSelectedChips();
        onDraftChange();
        return;
    }
    if (selectedTags.length >= MAX_TAGS) {
        showToast('标签最多选择' + MAX_TAGS + '个', 'warning');
        return;
    }
    selectedTags.push({ id: tagId, name: tagName });
    renderTagPool();
    renderSelectedChips();
    onDraftChange();
    var input = document.getElementById('tagSearchInput');
    if (input) input.value = '';
    hideDropdown();
}

function removeTag(idx) {
    if (idx < 0 || idx >= selectedTags.length) return;
    selectedTags.splice(idx, 1);
    renderTagPool();
    renderSelectedChips();
    onDraftChange();
}

function renderSelectedChips() {
    var container = document.getElementById('selectedTags');
    if (!container) return;
    container.textContent = '';

    selectedTags.forEach(function(t, i) {
        var chip = document.createElement('span');
        chip.className = 'tag-chip tag-chip-selected';
        chip.title = '点击移除';
        chip.textContent = t.id != null ? t.name : (t.name + ' (新)');

        var removeIcon = document.createElement('i');
        removeIcon.className = 'bi bi-x';
        removeIcon.addEventListener('click', function(e) {
            e.stopPropagation();
            removeTag(i);
        });
        chip.appendChild(removeIcon);
        chip.addEventListener('click', function() {
            removeTag(i);
        });
        container.appendChild(chip);
    });
}

// 创建新标签（只进前端待提交列表，发布时由后端在事务内创建）
function tryCreateTag(rawName) {
    var name = String(rawName == null ? '' : rawName).trim();
    var reason = validateTagName(name);
    if (reason) {
        showToast(reason, 'warning');
        return false;
    }
    if (selectedTags.some(function(s) { return String(s.name).toLowerCase() === name.toLowerCase(); })) {
        showToast('标签「' + name + '」已添加', 'warning');
        return false;
    }
    if (selectedTags.length >= MAX_TAGS) {
        showToast('标签最多选择' + MAX_TAGS + '个', 'warning');
        return false;
    }
    selectedTags.push({ id: null, name: name });
    renderTagPool();
    renderSelectedChips();
    onDraftChange();
    var input = document.getElementById('tagSearchInput');
    if (input) input.value = '';
    hideDropdown();
    return true;
}

// 展示所有尚未选中的标签（点 + 或聚焦搜索框时触发）
function showAllTagsDropdown() {
    var dropdown = document.getElementById('tagSearchDropdown');
    var results = document.getElementById('tagSearchResults');
    var createHint = document.getElementById('tagCreateHint');
    if (!dropdown || !results) return;

    pendingNewTagName = '';
    if (createHint) createHint.style.display = 'none';

    var available = getKnownTags().filter(function(t) {
        return !selectedTags.some(function(s) { return s.id === t.id; });
    });
    results.textContent = '';

    if (available.length === 0) {
        var empty = document.createElement('div');
        empty.className = 'tag-dropdown-empty';
        empty.textContent = '所有标签已选完';
        results.appendChild(empty);
        dropdown.style.display = 'block';
        return;
    }

    available.slice(0, 8).forEach(function(t) {
        results.appendChild(buildTagDropdownItem(t));
    });
    if (available.length > 8) {
        var more = document.createElement('div');
        more.className = 'tag-dropdown-empty';
        more.textContent = '还有 ' + (available.length - 8) + ' 个标签，请搜索筛选';
        results.appendChild(more);
    }
    dropdown.style.display = 'block';
}

function searchTags(q) {
    var dropdown = document.getElementById('tagSearchDropdown');
    var results = document.getElementById('tagSearchResults');
    var createHint = document.getElementById('tagCreateHint');
    var newNameSpan = document.getElementById('tagNewName');
    if (!dropdown || !results) return;

    var trimmed = String(q == null ? '' : q).trim();
    var keyword = trimmed.toLowerCase();
    // 从 allTags 中搜索（不在 selected 中的）
    var matched = getKnownTags().filter(function(t) {
        return t.tagName.toLowerCase().indexOf(keyword) !== -1 &&
               !selectedTags.some(function(s) { return s.id === t.id; });
    });

    results.textContent = '';
    matched.slice(0, 6).forEach(function(t) {
        results.appendChild(buildTagDropdownItem(t));
    });

    var exactMatch = getKnownTags().some(function(t) { return t.tagName.toLowerCase() === keyword; });
    var alreadySelected = selectedTags.some(function(s) { return String(s.name).toLowerCase() === keyword; });
    if (trimmed && !exactMatch && !alreadySelected) {
        pendingNewTagName = trimmed;
        if (newNameSpan) newNameSpan.textContent = trimmed;
        if (createHint) createHint.style.display = 'block';
    } else {
        pendingNewTagName = '';
        if (createHint) createHint.style.display = 'none';
    }

    var hasResult = results.childNodes.length > 0;
    dropdown.style.display = (hasResult || (createHint && createHint.style.display !== 'none')) ? 'block' : 'none';
}

function handleTagInput() {
    var input = document.getElementById('tagSearchInput');
    if (!input) return;
    var q = input.value.trim();
    if (!q) return;

    var exact = getKnownTags().find(function(t) {
        return t.tagName.toLowerCase() === q.toLowerCase() &&
               !selectedTags.some(function(s) { return s.id === t.id; });
    });
    if (exact) {
        selectTag(exact.id, exact.tagName);
        input.value = '';
        return;
    }
    // 新标签名先校验，不合法给出具体原因，输入不清空便于修改
    tryCreateTag(q);
}

function hideDropdown() {
    var dropdown = document.getElementById('tagSearchDropdown');
    if (dropdown) dropdown.style.display = 'none';
    pendingNewTagName = '';
}

// 收集标签提交数据：已有标签走 tagIds，新标签名走 newTagNames（后端统一创建）
function buildTagPayload() {
    var tagIds = [];
    var newTagNames = [];
    var seenNewNames = {};
    selectedTags.forEach(function(t) {
        if (t.id != null) {
            tagIds.push(t.id);
            return;
        }
        var name = String(t.name || '').trim();
        if (!name) return;
        var key = name.toLowerCase();
        if (seenNewNames[key]) return;
        seenNewNames[key] = true;
        newTagNames.push(name);
    });
    return { tagIds: tagIds.join(','), newTagNames: newTagNames.join(',') };
}

// 绑定标签选择器交互
function initTagSelector() {
    initTags();

    var input = document.getElementById('tagSearchInput');
    if (input) {
        // 键入时搜索
        input.addEventListener('input', function() {
            clearTimeout(tagSearchTimer);
            var q = this.value.trim();
            if (!q) { showAllTagsDropdown(); return; }
            tagSearchTimer = setTimeout(function() { searchTags(q); }, 150);
        });
        // 回车添加
        input.addEventListener('keydown', function(e) {
            if (e.key === 'Enter') {
                e.preventDefault();
                handleTagInput();
            }
        });
        // 聚焦时展示所有可选标签
        input.addEventListener('focus', function() {
            var q = this.value.trim();
            if (q) { searchTags(q); }
            else { showAllTagsDropdown(); }
        });
    }

    // + 按钮：点击展开所有可选标签
    var addBtn = document.getElementById('tagAddBtn');
    if (addBtn) {
        addBtn.addEventListener('click', function(e) {
            e.stopPropagation();
            var dropdown = document.getElementById('tagSearchDropdown');
            if (dropdown && dropdown.style.display === 'block') {
                hideDropdown();
            } else {
                showAllTagsDropdown();
                var searchInput = document.getElementById('tagSearchInput');
                if (searchInput) searchInput.focus();
            }
        });
    }

    // 下拉框中“创建新标签”的点击
    var createHint = document.getElementById('tagCreateHint');
    if (createHint) {
        createHint.addEventListener('click', function() {
            if (pendingNewTagName) tryCreateTag(pendingNewTagName);
        });
    }

    // 点击外部关闭下拉
    document.addEventListener('click', function(e) {
        var block = document.querySelector('.tag-block');
        if (block && !block.contains(e.target)) {
            hideDropdown();
        }
    });
}

// ==================== 封面图片（延迟上传：选文件时仅预览，发布时上传） ====================
function showCoverPreview(url) {
    var img = document.getElementById('coverPreviewImg');
    var preview = document.getElementById('coverPreview');
    var placeholder = document.getElementById('coverPlaceholder');
    if (img) {
        if (url) img.src = url;
        else img.removeAttribute('src');
    }
    if (preview) preview.style.display = url ? 'block' : 'none';
    if (placeholder) placeholder.style.display = url ? 'none' : 'flex';
}

// 服务端/草稿恢复封面后，统一把预览切到目标 URL（释放旧的 blob URL）
function replaceCoverPreviewUrl(url) {
    var img = document.getElementById('coverPreviewImg');
    if (img && img.src && img.src.indexOf('blob:') === 0) {
        URL.revokeObjectURL(img.src);
    }
    showCoverPreview(url);
}

function removeCover() {
    var img = document.getElementById('coverPreviewImg');
    if (img && img.src && img.src.indexOf('blob:') === 0) {
        URL.revokeObjectURL(img.src);
    }
    _pendingCoverBase64 = null;
    var urlInput = document.getElementById('coverImageUrl');
    if (urlInput) urlInput.value = '';
    showCoverPreview('');
    onDraftChange();
}

// 读取封面文件：限 5MB，blob URL 即时预览 + base64 暂存待发布上传
function handleCoverFile(file) {
    if (!file) return false;
    if (!file.type || file.type.indexOf('image/') !== 0) {
        showToast('请选择图片文件', 'warning');
        return false;
    }
    if (file.size > MAX_IMAGE_SIZE) {
        showToast('封面图片大小不能超过 ' + MAX_IMAGE_MB + 'MB，请压缩后重试', 'error');
        return false;
    }
    var img = document.getElementById('coverPreviewImg');
    if (img && img.src && img.src.indexOf('blob:') === 0) {
        URL.revokeObjectURL(img.src);
    }
    showCoverPreview(URL.createObjectURL(file));
    var urlInput = document.getElementById('coverImageUrl');
    if (urlInput) urlInput.value = '';

    var reader = new FileReader();
    reader.onload = function(e) {
        _pendingCoverBase64 = e.target.result;
        onDraftChange();
    };
    reader.onerror = function() {
        showToast('封面图片读取失败，请重新选择', 'error');
    };
    reader.readAsDataURL(file);
    return true;
}

function initCoverUpload() {
    var coverArea = document.getElementById('coverUploadArea');
    var coverInput = document.getElementById('coverImageFile');
    var removeBtn = document.getElementById('coverRemoveBtn');
    var urlInput = document.getElementById('coverImageUrl');
    if (!coverArea || !coverInput) return;

    // 编辑模式下回显已有封面（COS URL）
    var existingCover = urlInput ? urlInput.value.trim() : '';
    if (existingCover) showCoverPreview(existingCover);

    // 点击区域触发文件选择
    coverArea.addEventListener('click', function() {
        coverInput.click();
    });

    // 文件选择后转 base64 暂存（不上传），预览用 blob URL
    coverInput.addEventListener('change', function() {
        var file = coverInput.files && coverInput.files[0];
        if (!file) return;
        if (!handleCoverFile(file)) coverInput.value = '';
    });

    // 拖拽上传支持
    coverArea.addEventListener('dragover', function(e) { e.preventDefault(); });
    coverArea.addEventListener('drop', function(e) {
        e.preventDefault();
        var files = e.dataTransfer ? e.dataTransfer.files : null;
        if (!files || !files.length) return;
        handleCoverFile(files[0]);
    });

    // 移除封面
    if (removeBtn) {
        removeBtn.addEventListener('click', function(e) {
            e.stopPropagation();
            removeCover();
        });
    }
}

// ==================== 草稿保存与恢复（localStorage，新稿/编辑稿分 key） ====================
function getDraftKey() {
    var blogId = getEditingBlogId();
    return blogId > 0 ? (DRAFT_KEY_PREFIX + '_edit_' + blogId) : (DRAFT_KEY_PREFIX + '_new');
}

function collectDraft() {
    var titleInput = document.getElementById('title');
    var contentEl = document.getElementById('content');
    var coverUrlInput = document.getElementById('coverImageUrl');
    var content = '';
    if (!editorFallbackActive && editor && typeof editor.getMarkdown === 'function') {
        content = editor.getMarkdown();
    } else if (contentEl) {
        content = contentEl.value;
    }
    return {
        blogId: getEditingBlogId(),
        title: titleInput ? titleInput.value : '',
        content: content,
        tags: selectedTags.map(function(t) { return { id: t.id, name: t.name }; }),
        coverBase64: _pendingCoverBase64 || null,
        coverUrl: coverUrlInput ? coverUrlInput.value : '',
        savedAt: Date.now()
    };
}

function draftHasContent(draft) {
    if (!draft) return false;
    if (draft.title && String(draft.title).trim()) return true;
    if (draft.content && String(draft.content).trim()) return true;
    if (draft.tags && draft.tags.length) return true;
    if (draft.coverBase64 || draft.coverUrl) return true;
    return false;
}

function readDraftFromStorage() {
    var raw = null;
    var sourceKey = getDraftKey();
    try {
        raw = localStorage.getItem(sourceKey);
    } catch (e) {
        return null;
    }
    // 兼容旧版本单一草稿 key（仅新稿模式）
    if (!raw && getEditingBlogId() === 0) {
        try {
            sourceKey = LEGACY_DRAFT_KEY;
            raw = localStorage.getItem(sourceKey);
        } catch (e2) {
            raw = null;
        }
    }
    if (!raw) return null;
    try {
        var draft = JSON.parse(raw);
        if (!draft || typeof draft !== 'object') throw new Error('草稿格式不正确');
        return draft;
    } catch (e3) {
        try { localStorage.removeItem(sourceKey); } catch (e4) { /* 忽略 */ }
        return null;
    }
}

// 保存到 localStorage；返回 ok（完整）/ degraded（去掉封面后保存）/ failed
function saveDraftToStorage(silent) {
    var draft = collectDraft();
    var key = getDraftKey();
    try {
        localStorage.setItem(key, JSON.stringify(draft));
        return 'ok';
    } catch (e) {
        // 本地存储空间不足（常见于正文含 base64 大图）：去掉封面 base64 再试一次
        draft.coverBase64 = null;
        try {
            localStorage.setItem(key, JSON.stringify(draft));
            return 'degraded';
        } catch (e2) {
            if (!silent) return 'failed';
            if (!draftQuotaWarned) {
                draftQuotaWarned = true;
                showToast('草稿自动保存失败：正文图片过大超出本地存储，请及时发布或手动备份', 'warning');
            }
            return 'failed';
        }
    }
}

// 顶部自动保存状态提示（纯 DOM 构建，避免字符串拼接）
function updateDraftStatus(text, dirty) {
    var el = document.getElementById('wbDraftStatus');
    if (!el) return;
    el.classList.toggle('is-dirty', !!dirty);
    el.textContent = '';
    var icon = document.createElement('i');
    icon.className = 'bi ' + (dirty ? 'bi-pencil' : 'bi-cloud-check');
    el.appendChild(icon);
    el.appendChild(document.createTextNode(' ' + text));
}

function formatClockTime() {
    try {
        return new Date().toLocaleTimeString('zh-CN', { hour12: false, hour: '2-digit', minute: '2-digit' });
    } catch (e) {
        return '';
    }
}

// 手动“保存草稿”按钮
function saveDraftManually() {
    if (isPublished) return;
    var result = saveDraftToStorage(false);
    if (result === 'ok') {
        draftDirty = false;
        updateDraftStatus('草稿已保存 ' + formatClockTime(), false);
        showToast('草稿已保存', 'success');
    } else if (result === 'degraded') {
        draftDirty = false;
        updateDraftStatus('草稿已保存 ' + formatClockTime(), false);
        showToast('草稿已保存（本地空间有限，封面未包含在草稿中）', 'warning');
    } else {
        showToast('草稿保存失败：本地存储空间不足，请复制正文后手工备份', 'error');
    }
}

// 清除草稿（发布成功后调用）
function clearDraft() {
    try {
        localStorage.removeItem(getDraftKey());
        if (getEditingBlogId() === 0) {
            localStorage.removeItem(LEGACY_DRAFT_KEY);
        }
    } catch (e) {
        // localStorage 不可用时忽略
    }
}

// 有修改 → 标记 dirty 并安排节流保存
function onDraftChange() {
    if (isApplyingDraft) return;
    draftDirty = true;
    updateDraftStatus('有修改未保存', true);
    scheduleDraftAutoSave();
}

function scheduleDraftAutoSave() {
    if (draftSaveTimer) return; // 节流：5s 窗口内只安排一次
    draftSaveTimer = setTimeout(function() {
        draftSaveTimer = null;
        if (!draftDirty) return;
        var draft = collectDraft();
        if (!draftHasContent(draft)) return;
        if (saveDraftToStorage(true) !== 'failed') {
            draftDirty = false;
            updateDraftStatus('草稿已自动保存 ' + formatClockTime(), false);
        }
    }, DRAFT_SAVE_INTERVAL);
}

function cancelDraftAutoSave() {
    if (draftSaveTimer) {
        clearTimeout(draftSaveTimer);
        draftSaveTimer = null;
    }
    draftDirty = false;
}

// 监听编辑器 change 事件（编辑器可能晚于页面初始化完成）
function bindEditorDraftEvents() {
    if (editor && editor.cm) {
        editor.cm.on('change', onDraftChange);
        return;
    }
    if (editorDraftBindRetries >= 50) return;
    editorDraftBindRetries++;
    setTimeout(bindEditorDraftEvents, 200);
}

// 恢复编辑器正文（编辑器未就绪时轮询等待；降级模式直接写 textarea）
function setEditorContent(markdown, retries) {
    retries = retries || 0;
    if (editorFallbackActive) {
        var contentEl = document.getElementById('content');
        if (contentEl) contentEl.value = markdown || '';
        return;
    }
    if (editor && editor.cm) {
        isApplyingDraft = true;
        try {
            editor.cm.setValue(markdown || '');
        } finally {
            isApplyingDraft = false;
        }
        return;
    }
    if (retries >= 50) return;
    setTimeout(function() { setEditorContent(markdown, retries + 1); }, 200);
}

function restoreDraftTags(tags) {
    var restored = [];
    var seen = {};
    var skipped = 0;

    (tags || []).forEach(function(t) {
        if (!t) { skipped++; return; }
        var name = String(t.name || '').trim();
        if (!name) { skipped++; return; }
        if (t.id == null && validateTagName(name)) { skipped++; return; }
        var key = name.toLowerCase();
        if (seen[key]) return;
        seen[key] = true;
        restored.push({ id: t.id == null ? null : t.id, name: name });
    });

    if (restored.length > MAX_TAGS) restored = restored.slice(0, MAX_TAGS);
    selectedTags = restored;
    renderTagPool();
    renderSelectedChips();
    if (skipped > 0) {
        showToast('草稿中有 ' + skipped + ' 个标签不合法，已忽略', 'warning');
    }
}

function restoreDraftCover(draft) {
    var urlInput = document.getElementById('coverImageUrl');
    _pendingCoverBase64 = null;
    if (draft.coverBase64) {
        _pendingCoverBase64 = draft.coverBase64;
        if (urlInput) urlInput.value = '';
        showCoverPreview(draft.coverBase64);
    } else if (draft.coverUrl) {
        if (urlInput) urlInput.value = draft.coverUrl;
        showCoverPreview(draft.coverUrl);
    } else {
        if (urlInput) urlInput.value = '';
        showCoverPreview('');
    }
}

function applyDraft(draft) {
    var titleInput = document.getElementById('title');
    if (titleInput) titleInput.value = draft.title || '';
    setEditorContent(draft.content || '');
    restoreDraftTags(draft.tags);
    restoreDraftCover(draft);
    draftDirty = false;
    updateDraftStatus('已恢复本地草稿', false);
    showToast('草稿已恢复', 'success');
}

// 打开页面若发现草稿，先询问是否恢复，绝不静默覆盖当前编辑内容
async function checkAndRestoreDraft() {
    var draft = readDraftFromStorage();
    if (!draft || !draftHasContent(draft)) return;

    var timeText = formatDraftTime(draft.savedAt);
    var message = '检测到本地未发布的草稿' + (timeText ? '（保存于 ' + timeText + '）' : '') + '，是否恢复？';

    var shouldRestore = false;
    try {
        if (typeof showConfirmDialog === 'function') {
            shouldRestore = await showConfirmDialog(message);
        } else {
            shouldRestore = window.confirm(message);
        }
    } catch (e) {
        shouldRestore = false;
    }
    if (!shouldRestore) return;

    applyDraft(draft);
}

function initDraft() {
    // 手动保存草稿按钮
    var saveBtn = document.getElementById('saveDraftBtn');
    if (saveBtn) saveBtn.addEventListener('click', saveDraftManually);

    // 标题输入、编辑器（或降级 textarea）内容变化都触发自动保存
    var titleInput = document.getElementById('title');
    if (titleInput) titleInput.addEventListener('input', onDraftChange);
    var contentTextarea = document.getElementById('content');
    if (contentTextarea) contentTextarea.addEventListener('input', onDraftChange);
    bindEditorDraftEvents();

    // 离开页面时若有未保存到草稿的修改，提示确认
    window.addEventListener('beforeunload', function(e) {
        if (isPublished) return;
        if (!draftDirty) return;
        e.preventDefault();
        e.returnValue = '';
        return '';
    });
}

// ==================== 发布博客 ====================
// 禁用/恢复发布按钮，并切换文案，避免重复提交
function setPublishButtonBusy(busy) {
    var btn = document.querySelector('#publishForm button[type="submit"]');
    if (!btn) return;
    btn.disabled = busy;
    var label = btn.querySelector('span');
    if (!label) return;
    if (busy) {
        if (publishBtnOriginalLabel === null) publishBtnOriginalLabel = label.textContent;
        label.textContent = getEditingBlogId() > 0 ? '保存中...' : '发布中...';
    } else if (publishBtnOriginalLabel !== null) {
        label.textContent = publishBtnOriginalLabel;
        publishBtnOriginalLabel = null;
    }
}

// 从失败响应里提取可读错误信息
async function readErrorMessage(res) {
    var text = '';
    try {
        text = await res.text();
    } catch (e) {
        text = '';
    }
    if (text) {
        try {
            var json = JSON.parse(text);
            if (json && (json.msg || json.message)) {
                return String(json.msg || json.message);
            }
        } catch (e2) {
            // 非 JSON 错误响应，按纯文本处理
        }
        text = text.replace(/<[^>]*>/g, '').trim();
        if (text.length > 120) text = text.slice(0, 120) + '...';
        if (text) return text;
    }
    return 'HTTP ' + res.status;
}

async function handlePublishSubmit(e) {
    e.preventDefault();

    // FLOW-01：提交锁 + 已成功标记，防止重复提交
    if (isSubmitting || isPublished) return;

    var isEdit = getEditingBlogId() > 0;
    var blogId = getEditingBlogId();
    var formAction = isEdit ? '/blogs/update' : '/blogs/publish';

    var titleInput = document.getElementById('title');
    var contentEl = document.getElementById('content');
    var coverEl = document.getElementById('coverImageUrl');
    var rawTitle = titleInput ? titleInput.value : '';
    var rawContent = contentEl ? contentEl.value : '';

    // 正文以编辑器 Markdown 为准回填隐藏 textarea；编辑器降级时直接用 textarea 内容
    if (!editorFallbackActive && editor && typeof editor.getMarkdown === 'function') {
        rawContent = editor.getMarkdown();
        if (contentEl) contentEl.value = rawContent;
    }

    // ---- 本地校验：全部通过后才进入提交状态 ----
    if (rawTitle.length > 255) {
        showToast('标题不能超过255个字符', 'warning');
        return;
    }
    if (!rawContent.trim()) {
        showToast('正文不能为空，请先输入内容', 'warning');
        return;
    }
    if (selectedTags.length === 0) {
        showToast('请至少选择一个标签！', 'warning');
        return;
    }
    if (selectedTags.length > MAX_TAGS) {
        showToast('标签最多选择' + MAX_TAGS + '个', 'warning');
        return;
    }

    // 新标签名逐个校验（草稿恢复的标签也走这里，避免非法名破坏提交格式）
    var invalidTagReason = '';
    selectedTags.forEach(function(t) {
        if (invalidTagReason || t.id != null) return;
        var name = String(t.name || '').trim();
        var reason = validateTagName(name);
        if (reason) invalidTagReason = '标签「' + name + '」不合法：' + reason;
    });
    if (invalidTagReason) {
        showToast(invalidTagReason, 'warning');
        return;
    }

    // 封面待上传时预检大小
    if (_pendingCoverBase64 && estimateBase64Bytes(_pendingCoverBase64) > MAX_IMAGE_SIZE) {
        showToast('封面图片大小不能超过 ' + MAX_IMAGE_MB + 'MB，请重新选择', 'error');
        return;
    }

    // 正文 base64 图片预检大小（与后端 5MB 限制一致）
    var bodyMatches = collectBase64Images(rawContent);
    var oversizedCount = bodyMatches.filter(function(m) {
        return estimateBase64Bytes(m.dataUrl) > MAX_IMAGE_SIZE;
    }).length;
    if (oversizedCount > 0) {
        showToast('有 ' + oversizedCount + ' 张图片大小超过 ' + MAX_IMAGE_MB + 'MB，请压缩或删除后重试', 'error');
        return;
    }

    // FLOW-06：已有标签拼 tagIds，新标签名拼 newTagNames，一起随发布/更新请求提交
    var tagPayload = buildTagPayload();
    var finalContent = rawContent;
    var finalCover = coverEl ? coverEl.value : '';

    // FLOW-01：进入提交立即上锁 + 禁用按钮 + 展示全流程遮罩
    isSubmitting = true;
    setPublishButtonBusy(true);
    showPublishOverlay(isEdit ? '正在保存修改...' : '正在发布...');

    try {
        // 1) 新选择的封面（base64）先上传，失败即中止发布
        if (_pendingCoverBase64) {
            showPublishOverlay('正在上传封面...');
            var coverResult = await uploadSingleBase64(_pendingCoverBase64);
            if (!coverResult.url) {
                showToast('封面上传失败：' + (coverResult.error || '未知错误') + '，已中止发布', 'error');
                return;
            }
            finalCover = coverResult.url;
            _pendingCoverBase64 = null;
            if (coverEl) coverEl.value = finalCover;
            replaceCoverPreviewUrl(finalCover);
        }

        // 2) 正文 base64 图片批量上传，任意一张失败即中止（不再继续发布）
        if (bodyMatches.length > 0) {
            showPublishOverlay('正在上传正文图片...');
            var batchResult = await uploadBase64Batch(bodyMatches, function(current, total) {
                updatePublishProgress(current, total);
            });
            if (batchResult.failed.length > 0) {
                var firstError = batchResult.failed[0].error ? '（' + batchResult.failed[0].error + '）' : '';
                showToast('有 ' + batchResult.failed.length + ' 张图片上传失败' + firstError + '，已中止发布，请重试', 'error');
                return;
            }
            finalContent = replaceBase64InMarkdown(rawContent, batchResult.urlMap);
            if (contentEl) contentEl.value = finalContent;
        }

        // 3) 一次性提交：内容 + 封面 + 标签（新标签由后端在事务内创建）
        showPublishOverlay(isEdit ? '正在保存修改...' : '正在提交发布...');
        var body = new URLSearchParams();
        body.append('title', rawTitle);
        body.append('content', finalContent);
        if (isEdit) body.append('id', String(blogId));
        body.append('tagIds', tagPayload.tagIds);
        body.append('newTagNames', tagPayload.newTagNames);
        body.append('coverImage', finalCover);

        var res = await authFetch(formAction, {
            method: 'POST',
            headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
            body: body
        });
        if (!res.ok) {
            throw new Error(await readErrorMessage(res));
        }
        var json = await res.json();

        // 只有服务端明确返回 code=200 才提示成功、清草稿、跳转
        if (json && json.code === 200) {
            isPublished = true;
            cancelDraftAutoSave();
            clearDraft();
            showToast(json.msg || (isEdit ? '更新成功' : '发布成功'), 'success');
            setTimeout(function() {
                location.href = isEdit ? ('/blogs/read/' + blogId) : '/';
            }, 1200);
        } else {
            showToast((json && json.msg) || '发布失败，请重试', 'error');
        }
    } catch (err) {
        console.error('发布失败', err);
        var message = err && err.message ? err.message : String(err || '网络异常');
        if (message.length > 120) message = message.slice(0, 120) + '...';
        showToast('发布失败：' + message, 'error');
    } finally {
        // 恢复锁、按钮与遮罩；失败时用户可以修改后重试
        isSubmitting = false;
        if (!isPublished) setPublishButtonBusy(false);
        hidePublishOverlay();
    }
}

// ==================== 页面初始化 ====================
function initWriteBlogPage() {
    initTagSelector();
    initCoverUpload();
    initDraft();
    initEmojiPanel();

    var form = document.getElementById('publishForm');
    if (form) form.addEventListener('submit', handlePublishSubmit);

    // 打开页面若发现草稿，先询问是否恢复
    checkAndRestoreDraft().catch(function(err) {
        console.error('恢复草稿失败', err);
    });
}

document.addEventListener('DOMContentLoaded', initWriteBlogPage);
