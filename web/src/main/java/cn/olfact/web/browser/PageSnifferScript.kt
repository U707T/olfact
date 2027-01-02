package cn.olfact.web.browser

import java.util.UUID

/**
 * 页面内资源钩子脚本（对齐 cat-catch `catch-script/catch.js` + `js/content-script.js` 的资源发现部分）。
 *
 * 在 document-start 注入（含 iframe），做以下事，全部包在 try/catch 里，出错不影响页面：
 * 1. `performance.getEntriesByType('resource')` 扫描（定期 + load + visibilitychange）——浏览器已经
 *    加载过的所有子资源（img/script/css/font/xhr/fetch/media/其他）都有 name、initiatorType、
 *    transferSize、encodedBodySize、responseStatus；这是「所有资源」的主来源。
 * 2. Hook `XMLHttpRequest.open/send` 与 `fetch`：拿到 `responseURL`、`getResponseHeader('content-type')`、
 *    状态码；覆盖从 JS 发起、不一定出现在 performance 里的请求（含二进制/流）。
 * 3. 扫描 DOM：`video/audio/source/img/picture source/iframe/embed/object/a[download]/link[href]/script[src]`，
 *    取 `currentSrc/src/poster/href/download`；MutationObserver 观察新增节点（懒加载、动态插入）。
 * 4. Hook `URL.createObjectURL`：对 MediaSource/MediaStream 生成的 `blob:` 地址标注为 MSE/流（这类地址
 *    无法用普通下载器直接拉取，但要在列表里让用户看到并知道原因）。
 * 5. 合并去重后节流批量上报（600ms 一次；页面隐藏/卸载时 flush），单条/单批都有上限，避免拖慢页面。
 *
 * 原生侧通过随机名字的 JavascriptInterface 接收（见 [PageSnifferBridge]），接口对象名与 capability 由
 * [build] 参数传入并 JSON 转义。脚本幂等（window.__olfactSnifferInstalled）。
 */
object PageSnifferScript {

    const val INTERFACE_PREFIX = "__olfactSniffer_"

    /** 生成一次 WebView 实例的接口名（随机后缀，不暴露固定名字）。 */
    fun interfaceName(): String = INTERFACE_PREFIX + UUID.randomUUID().toString().replace("-", "").take(12)

    /**
     * @param interfaceName 注册到 WebView 的 JavascriptInterface 对象名
     * @param capability 一次性令牌（[PageSnifferBridge] 校验）
     * @param videoExts/audioExts/imageExts 扩展名提示（来自 [ResourceClassifier]，仅用于归类 blob/data 以外的 URL）
     */
    fun build(
        interfaceName: String,
        capability: String,
        videoExts: List<String> = ResourceClassifier.VIDEO_EXT_HINT,
        audioExts: List<String> = ResourceClassifier.AUDIO_EXT_HINT,
        imageExts: List<String> = ResourceClassifier.IMAGE_EXT_HINT
    ): String {
        val iface = org.json.JSONObject.quote(interfaceName)
        val cap = org.json.JSONObject.quote(capability)
        val video = org.json.JSONArray(videoExts).toString()
        val audio = org.json.JSONArray(audioExts).toString()
        val image = org.json.JSONArray(imageExts).toString()
        return SCRIPT.replace("__IFACE__", iface)
            .replace("__CAP__", cap)
            .replace("__VIDEO_EXTS__", video)
            .replace("__AUDIO_EXTS__", audio)
            .replace("__IMAGE_EXTS__", image)
    }

    /**
     * [build] 的缓存版本（生产调用点用这个）。
     *
     * 一个 WebView 的接口名与 capability 在它整个生命周期里不变，而同一份脚本每次导航会被
     * document-start 注册与兜底注入重复构建 2 次以上（`injectScripts` 在 onBeforeNavigate 与
     * onPageStarted 各一次）。脚本约 13 KB，构建要对整串做 5 次 replace 并序列化 3 个扩展名数组；
     * 本机 JDK21 微基准 0.138 ms/次，缓存后重复调用只做一次哈希查找（0.003 ms/次，约 43x）。
     * 输出与 [build] 逐字节一致。
     * 只缓存默认扩展名列表（生产调用方不传自定义列表），按最近使用淘汰，最多 [CACHE_LIMIT] 份。
     */
    @Synchronized
    fun buildCached(interfaceName: String, capability: String): String {
        val key = interfaceName + '\u0000' + capability
        cache[key]?.let { return it }
        return build(interfaceName, capability).also { cache[key] = it }
    }

    private val cache = object : LinkedHashMap<String, String>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > CACHE_LIMIT
    }

    /** 测试隔离用：清空构建缓存。 */
    internal fun clearCacheForTests() {
        synchronized(this) { cache.clear() }
    }

    const val CACHE_LIMIT = 8

    private val SCRIPT: String = """
(function(){
  try {
    if (window.__olfactSnifferInstalled) return;
    window.__olfactSnifferInstalled = true;
    var IFACE = __IFACE__, CAP = __CAP__;
    var VIDEO_EXTS = __VIDEO_EXTS__, AUDIO_EXTS = __AUDIO_EXTS__, IMAGE_EXTS = __IMAGE_EXTS__;
    var MAX_PENDING = 400, MAX_URL = 4096, FLUSH_MS = 600, MAX_SCAN_NODES = 600;
    var pending = Object.create(null), pendingCount = 0, timer = null;
    var blobKinds = Object.create(null);
    var seenPerf = new Map(), seenDom = new Map();
    // 可容纳一轮完整扫描（最多 2240 个 DOM 条目），长驻动态页按插入顺序淘汰。
    function remember(cache, key, value, limit){
      cache.set(key, value);
      if (cache.size > limit) cache.delete(cache.keys().next().value);
    }
    var frameTag = (window === window.top) ? 'top' : 'child';

    function str(v){ try { return v == null ? '' : String(v); } catch(e){ return ''; } }
    // removeJavascriptInterface 不会撤销已注入的 JS。桥不存在（总开关关闭）或页面
    // 隐藏时，扫描和 add 必须直接返回，不能继续给 WebView 主线程制造全 DOM 查询。
    function active(){
      try {
        var bridge = window[IFACE];
        return !!(bridge && typeof bridge.report === 'function') &&
          !(document.hidden || document.visibilityState === 'hidden');
      } catch(e){ return false; }
    }
    function norm(u){
      try {
        if (!u) return '';
        u = str(u).trim();
        if (!u || u.length > MAX_URL) return '';
        if (u.indexOf('data:') === 0) return u.length > 512 ? '' : u;
        if (u.indexOf('blob:') === 0) return u;
        if (u.indexOf('//') === 0) u = location.protocol + u;
        var abs = new URL(u, location.href).href;
        if (abs.indexOf('http:') !== 0 && abs.indexOf('https:') !== 0) return '';
        return abs.length > MAX_URL ? '' : abs;
      } catch(e){ return ''; }
    }
    function extOf(u){
      try { var m = new URL(u, location.href).pathname.toLowerCase().match(/\.([a-z0-9]{1,8})$/); return m ? m[1] : ''; } catch(e){ return ''; }
    }
    function kindOf(u, hint){
      if (hint) return hint;
      if (u.indexOf('blob:') === 0) return blobKinds[u] || '';
      var e = extOf(u);
      if (VIDEO_EXTS.indexOf(e) >= 0) return (e === 'm3u8' || e === 'm3u' || e === 'mpd' || e === 'm4s' || e === 'ts') ? 'stream' : 'video';
      if (AUDIO_EXTS.indexOf(e) >= 0) return 'audio';
      if (IMAGE_EXTS.indexOf(e) >= 0) return 'image';
      if (e === 'css') return 'style';
      if (e === 'js' || e === 'mjs') return 'script';
      if (e === 'woff' || e === 'woff2' || e === 'ttf' || e === 'otf' || e === 'eot') return 'font';
      if (e === 'json') return 'xhr';
      return '';
    }
    function add(url, info){
      try {
        if (!active()) return false;
        url = norm(url);
        if (!url) return;
        if (url.length > 512 && url.indexOf('data:') === 0) return;
        var k = info && info.by ? (info.by + '|' + url) : url;
        var cur = pending[k];
        if (!cur) {
          if (pendingCount >= MAX_PENDING) return;
          cur = pending[k] = { key: k, url: url, by: (info && info.by) || 'dom', frame: frameTag,
            pageUrl: str(location.href).slice(0, MAX_URL) };
          pendingCount++;
        }
        if (info) {
          if (info.kind && !cur.kind) cur.kind = info.kind;
          if (info.mime && !cur.mime) cur.mime = info.mime.slice(0, 120);
          if (info.size > 0 && !(cur.size > 0)) cur.size = info.size;
          if (info.title && !cur.title) cur.title = info.title.slice(0, 300);
          if (info.duration > 0 && !(cur.duration > 0)) cur.duration = info.duration;
          if (info.status > 0) cur.status = info.status;
          if (info.ext && !cur.ext) cur.ext = info.ext;
        }
        if (!cur.kind) { var kk = kindOf(url, info && info.kind); if (kk) cur.kind = kk; }
        schedule();
        return true;
      } catch(e){}
    }
    // source、播放器和下载链接可能分轮补齐同一 URL。仅成功入队才记忆，满队列下轮重试。
    function addDom(url, info){
      try {
        url = norm(url);
        if (!url) return;
        var old = seenDom.get(url);
        if (old && (!info.kind || old.kind) && (!info.title || old.title) &&
            (!(info.duration > 0) || old.duration)) return;
        var merged = { by: 'dom', kind: (old && old.kind) || info.kind,
          title: (old && old.title) || (info.title && info.title.slice(0, 300)),
          duration: (old && old.duration) || info.duration };
        if (add(url, merged)) remember(seenDom, url, merged, 2400);
      } catch(e){}
    }
    function schedule(){
      if (timer != null) return;
      timer = setTimeout(flush, FLUSH_MS);
    }
    function flush(){
      timer = null;
      try {
        var keys = [];
        for (var k in pending) { keys.push(k); if (keys.length >= ${PageSnifferBridge.MAX_ITEMS_PER_REPORT}) break; }
        if (!keys.length) return;
        var out = [], chars = 2;
        for (var i = 0; i < keys.length; i++) {
          var it = pending[keys[i]];
          if (!it) continue;
          var row = JSON.stringify({ url: it.url, pageUrl: it.pageUrl, by: it.by, frame: it.frame, kind: it.kind, mime: it.mime, size: it.size, title: it.title, duration: it.duration, status: it.status, ext: it.ext });
          chars += row.length + (out.length ? 1 : 0);
          if (chars > ${PageSnifferBridge.MAX_PAYLOAD_CHARS}) break;
          delete pending[keys[i]];
          pendingCount = Math.max(0, pendingCount - 1);
          out.push(row);
        }
        var bridge = window[IFACE];
        if (bridge && typeof bridge.report === 'function') {
          bridge.report(CAP, '[' + out.join(',') + ']');
        }
        if (pendingCount > 0) schedule();
      } catch(e){}
    }

    // ---- 1) performance resource entries ----
    function scanPerf(){
      try {
        if (!active()) return;
        if (!window.performance || !performance.getEntriesByType) return;
        var entries = performance.getEntriesByType('resource') || [];
        var limit = Math.min(entries.length, MAX_SCAN_NODES);
        for (var i = 0; i < limit; i++) {
          var e = entries[i];
          if (!e || !e.name) continue;
          var key = e.name + '|' + (e.initiatorType || '');
          if (seenPerf.has(key)) continue;
          var it = e.initiatorType || '';
          var kind = '';
          if (it === 'img' || it === 'image') kind = 'image';
          else if (it === 'css' || it === 'link') kind = '';
          else if (it === 'script') kind = 'script';
          else if (it === 'xmlhttprequest' || it === 'fetch' || it === 'beacon') kind = 'xhr';
          else if (it === 'video') kind = 'video';
          else if (it === 'audio') kind = 'audio';
          else if (it === 'other' || it === '') kind = '';
          var size = (e.transferSize && e.transferSize > 0) ? e.transferSize : ((e.encodedBodySize && e.encodedBodySize > 0) ? e.encodedBodySize : 0);
          if (add(e.name, { by: 'perf', kind: kind, size: size || undefined, status: e.responseStatus || undefined })) {
            remember(seenPerf, key, true, MAX_SCAN_NODES);
          }
        }
      } catch(e){}
    }

    // ---- 2) XHR / fetch hooks ----
    try {
      var XO = XMLHttpRequest.prototype.open, XS = XMLHttpRequest.prototype.send;
      XMLHttpRequest.prototype.open = function(method, url){
        try { this.__olfactUrl = url; } catch(e){}
        return XO.apply(this, arguments);
      };
      XMLHttpRequest.prototype.send = function(){
        try {
          var xhr = this;
          xhr.addEventListener('load', function(){
            try {
              var u = xhr.responseURL || xhr.__olfactUrl;
              var mime = '';
              try { mime = xhr.getResponseHeader('content-type') || ''; } catch(e){}
              var len = 0;
              try { len = parseInt(xhr.getResponseHeader('content-length') || '0', 10) || 0; } catch(e){}
              var st = xhr.status || 0;
              if (u && st >= 200 && st < 400) add(u, { by: 'xhr', mime: mime || undefined, size: len || undefined, status: st });
            } catch(e){}
          }, true);
        } catch(e){}
        return XS.apply(this, arguments);
      };
    } catch(e){}
    try {
      if (window.fetch) {
        var OF = window.fetch;
        window.fetch = function(input, init){
          var url = '';
          try { url = (typeof input === 'string') ? input : (input && input.url) || ''; } catch(e){}
          var p = OF.apply(this, arguments);
          try {
            p.then(function(resp){
              try {
                if (!resp) return;
                var st = resp.status || 0;
                if (st < 200 || st >= 400) return;
                var h = resp.headers;
                var mime = h && h.get ? (h.get('content-type') || '') : '';
                var len = h && h.get ? (parseInt(h.get('content-length') || '0', 10) || 0) : 0;
                add(resp.url || url, { by: 'fetch', mime: mime || undefined, size: len || undefined, status: st });
              } catch(e){}
            }, function(){});
          } catch(e){}
          return p;
        };
      }
    } catch(e){}

    // ---- 3) DOM scan + observer ----
    function scanDom(){
      try {
        if (!active()) return;
        var vids = document.querySelectorAll('video, audio');
        for (var i = 0; i < Math.min(vids.length, 80); i++) {
          var v = vids[i];
          var tag = v.tagName === 'AUDIO' ? 'audio' : 'video';
          var u = v.currentSrc || v.src || '';
          if (u) addDom(u, { by: 'dom', kind: (u.indexOf('blob:') === 0 && blobKinds[u]) ? blobKinds[u] : tag, duration: (isFinite(v.duration) ? v.duration * 1000 : 0) || undefined });
          if (v.poster) addDom(v.poster, { by: 'dom', kind: 'image' });
          var srcs = v.querySelectorAll ? v.querySelectorAll('source[src]') : [];
          for (var j = 0; j < Math.min(srcs.length, 20); j++) addDom(srcs[j].src || srcs[j].getAttribute('src'), { by: 'dom', kind: tag });
        }
        var imgs = document.querySelectorAll('img, picture source, input[type=image]');
        for (var k = 0; k < Math.min(imgs.length, 200); k++) {
          var im = imgs[k];
          var iu = im.currentSrc || im.src || (im.getAttribute && im.getAttribute('srcset') ? im.getAttribute('srcset').split(',')[0].split(' ')[0] : '');
          if (iu) addDom(iu, { by: 'dom', kind: 'image' });
        }
        var links = document.querySelectorAll('a[href], area[href]');
        for (var a = 0; a < Math.min(links.length, 200); a++) {
          var la = links[a];
          var href = la.href || '';
          if (!href) continue;
          var dl = la.hasAttribute && la.hasAttribute('download');
          var e = extOf(href);
          if (dl) addDom(href, { by: 'dom', title: la.getAttribute('download') || undefined });
          else if (e && (VIDEO_EXTS.indexOf(e) >= 0 || AUDIO_EXTS.indexOf(e) >= 0 || IMAGE_EXTS.indexOf(e) >= 0)) addDom(href, { by: 'dom' });
        }
        var embeds = document.querySelectorAll('iframe[src], embed[src], object[data], source[src]');
        for (var b = 0; b < Math.min(embeds.length, 80); b++) {
          var el = embeds[b];
          var eu = el.src || el.data || el.getAttribute('src') || el.getAttribute('data') || '';
          if (eu) addDom(eu, { by: 'dom' });
        }
      } catch(e){}
    }
    try {
      if (window.MutationObserver && document.documentElement) {
        var mo = new MutationObserver(function(muts){
          try {
            if (!active()) return;
            var n = 0;
            for (var i = 0; i < muts.length && n < 40; i++) {
              var added = muts[i].addedNodes || [];
              for (var j = 0; j < added.length && n < 40; j++) {
                var node = added[j];
                if (node && node.nodeType === 1) { n++; }
              }
            }
            if (n > 0) { clearTimeout(mo.__t); mo.__t = setTimeout(scanDom, 250); }
          } catch(e){}
        });
        mo.observe(document.documentElement, { childList: true, subtree: true });
      }
    } catch(e){}

    // ---- 4) URL.createObjectURL for MediaSource/MediaStream ----
    try {
      if (window.URL && URL.createObjectURL) {
        var OCO = URL.createObjectURL;
        URL.createObjectURL = function(obj){
          var url = OCO.apply(this, arguments);
          try {
            var name = (obj && obj.constructor && obj.constructor.name) || '';
            if (name === 'MediaSource') blobKinds[url] = 'mse';
            else if (name === 'MediaStream') blobKinds[url] = 'stream';
            if (name === 'MediaSource' || name === 'MediaStream') add(url, { by: 'mse', kind: blobKinds[url], title: name === 'MediaSource' ? 'MediaSource 流' : 'MediaStream 流' });
          } catch(e){}
          return url;
        };
      }
    } catch(e){}

    // ---- 5) periodic scans + lifecycle ----
    try {
      setTimeout(function(){ scanPerf(); scanDom(); }, 800);
      setTimeout(function(){ scanPerf(); scanDom(); }, 2500);
      setTimeout(function(){ scanPerf(); scanDom(); }, 6000);
      setInterval(function(){ scanPerf(); scanDom(); }, 4000);
      window.addEventListener('load', function(){ scanPerf(); scanDom(); flush(); }, true);
      document.addEventListener('DOMContentLoaded', function(){ scanDom(); scanPerf(); }, true);
      document.addEventListener('visibilitychange', function(){ if (document.visibilityState === 'hidden') { scanPerf(); flush(); } }, true);
      window.addEventListener('pagehide', function(){ scanPerf(); flush(); }, true);
    } catch(e){}
  } catch(e){}
})();
""".trimIndent()
}
