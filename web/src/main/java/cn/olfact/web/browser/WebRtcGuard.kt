package cn.olfact.web.browser

/**
 * WebRTC 关闭与 DNT（Do Not Track）隐私脚本。
 *
 * 默认关闭 WebRTC（对齐 Via 7.6.1 隐私项「Disable WebRTC」）：
 * - 在 document-start 移除/置空 `RTCPeerConnection`（含 webkit/moz/ms 前缀）、
 *   `RTCSessionDescription`、`RTCIceCandidate`、`RTCDataChannel`、`RTCRtpSender/Receiver/Transceiver`
 *   等构造器，页面脚本拿不到真实接口，也就无法通过 STUN 反射泄露真实 IP；
 * - 递归处理同源/跨源 iframe：包装 `HTMLIFrameElement.prototype.contentWindow` getter 并
 *   遍历 `window.frames`，每个子窗口同样禁用（Via 的 viaWebRtcDisabled 思路）；
 * - 同时让 `navigator.mediaDevices.getUserMedia / getDisplayMedia / enumerateDevices` 返回被拒绝的
 *   Promise，`navigator.getUserMedia` 等旧接口置空；
 * - 页面后续动态创建 iframe 时，`contentWindow` 的包装会继续生效。
 *
 * 注意：这是页面内 JS 层防护，不是内核级封禁。WebView 的原生 `onPermissionRequest`
 * 还会在 [BrowserChromeClient] 里二次拒绝采集；如果站点在页面脚本执行前就发起了媒体请求，
 * 由原生层兜底。开启「允许 WebRTC」后脚本不再注入，采集仍受系统权限约束。
 *
 * 该脚本是幂等的（`__olfactWebrtcDisabled` 标记），可以安全地在 document-start、
 * onPageStarted 兜底、onPageFinished 与设置变更后的 refresh 里重复执行。
 */
object WebRtcGuard {

    const val FLAG = "__olfactWebrtcDisabled"

    /** 被移除的构造器/接口名（覆盖主流浏览器前缀，与 Via 的列表一致并补 RTCDataChannel/RTCRtp*）。 */
    val BLOCKED_GLOBALS: List<String> = listOf(
        "RTCPeerConnection",
        "webkitRTCPeerConnection",
        "mozRTCPeerConnection",
        "msRTCPeerConnection",
        "RTCSessionDescription",
        "webkitRTCSessionDescription",
        "mozRTCSessionDescription",
        "RTCIceCandidate",
        "webkitRTCIceCandidate",
        "mozRTCIceCandidate",
        "RTCDataChannel",
        "RTCPeerConnectionIceEvent",
        "RTCPeerConnectionIceErrorEvent",
        "RTCRtpSender",
        "RTCRtpReceiver",
        "RTCRtpTransceiver",
        "RTCStatsReport"
    )

    /** 页面内禁用脚本（只在 WebRTC 关闭时注入）。 */
    fun script(): String = SCRIPT

    /**
     * 页面内**恢复**脚本：用户从「关闭」切到「开启 WebRTC」后，当前页面已移除的构造器
     * 不会自己回来，需要刷新；如果不想刷新，可以用这条在页面里重载一个隐藏 iframe 来
     * 重新获得干净的内核环境（不保证所有内核/站点都可行）。真正可靠的做法仍是刷新页面，
     * 因此设置页会提示并标记 reload。
     *
     * 这里不注入「恢复」逻辑（移除后不可逆），只提供常量供说明与测试使用。
     */
    const val REENABLE_HINT = "开启 WebRTC 后需要刷新当前页面才会恢复 RTC 接口"

    /**
     * 是否应注入 WebRTC 禁用脚本。`enabled` = 用户允许 WebRTC（设置项默认 false）。
     */
    fun shouldBlock(enabled: Boolean): Boolean = !enabled

    /**
     * 原生 `onPermissionRequest` 的资源授权策略（纯函数，便于 JVM 单测）。
     *
     * - WebRTC 关闭：拒绝摄像头/麦克风/屏幕采集等 WebRTC 相关资源；
     * - **EME / DRM（`RESOURCE_PROTECTED_MEDIA_ID`）与 WebRTC 无关**：它用于 Netflix / Disney+
     *   等受保护媒体播放。即使 WebRTC 关闭也按系统/站点策略放行，避免「关闭 WebRTC 把正版
     *   视频也关了」的误伤；
     * - WebRTC 开启：只授予系统已授权的采集资源；WebView 默认不弹系统权限框，未授权则拒绝，
     *   不静默给任意网页摄像头/麦克风；MIDI Sysex 一律拒绝（本应用无 MIDI 场景）。
     */
    fun grantedResources(
        webrtcEnabled: Boolean,
        requested: Array<String>,
        hasPermission: (String) -> Boolean
    ): Array<String> {
        return requested.filter { resource ->
            when (resource) {
                // EME/DRM 与 WebRTC 开关解耦：允许受保护媒体播放，不授予采集权限。
                PROTECTED_MEDIA_ID -> true
                VIDEO_CAPTURE -> webrtcEnabled && hasPermission(resource)
                AUDIO_CAPTURE -> webrtcEnabled && hasPermission(resource)
                MIDI_SYSEX -> false
                else -> false
            }
        }.toTypedArray()
    }

    // 与 android.webkit.PermissionRequest 的常量值一致；这里定义常量便于纯 JVM 测试
    // （app 的 android.jar 在单测里是空桩，读取静态字段会得到 null）。
    const val VIDEO_CAPTURE = "android.webkit.resource.VIDEO_CAPTURE"
    const val AUDIO_CAPTURE = "android.webkit.resource.AUDIO_CAPTURE"
    const val MIDI_SYSEX = "android.webkit.resource.MIDI_SYSEX"
    const val PROTECTED_MEDIA_ID = "android.webkit.resource.PROTECTED_MEDIA_ID"

    /** DNT（Do Not Track）：对齐「请勿跟踪」开关；关闭时返回 null 不注入。 */
    fun dntScript(enabled: Boolean): String? {
        if (!enabled) return null
        return "(function(){try{var n=window.Navigator&&window.Navigator.prototype;" +
            "if(n){Object.defineProperty(n,'doNotTrack',{get:function(){return '1';},configurable:true});}" +
            "try{Object.defineProperty(window,'doNotTrack',{get:function(){return '1';},configurable:true});}catch(e){}" +
            "}catch(e){}})();"
    }

    /**
     * 按当前配置拼出需要 document-start 注入的隐私脚本（无则空列表）。
     * WebRTC 关闭与 DNT 都开启时两条独立注入；WebRTC 一条可能很大，但只是常量字符串。
     */
    fun documentStartScripts(webrtcEnabled: Boolean, doNotTrack: Boolean): List<String> {
        val out = ArrayList<String>(2)
        if (shouldBlock(webrtcEnabled)) out.add(script())
        dntScript(doNotTrack)?.let { out.add(it) }
        return out
    }

    private val SCRIPT: String = buildString {
        append("(function(){")
        append("var __olfactNames=")
        append(BLOCKED_GLOBALS.joinToString(",", "[", "]") { "\"" + it + "\"" })
        append(";")
        // MediaDevices 的方法是原型上的访问器（不可写/只读），直接赋值在严格模式会抛，
        // 所以统一用 Object.defineProperty 覆盖；旧式 getUserMedia 同样处理。
        append("function __olfactOverride(obj,key,value){try{Object.defineProperty(obj,key,{value:value,configurable:true,writable:true});}catch(e){try{obj[key]=value;}catch(x){}}}")
        append("function __olfactDenyMedia(w){try{var n=w.navigator;if(!n)return;")
        append("try{var m=n.mediaDevices;if(m){var deny=function(){return Promise.reject(new Error('WebRTC disabled'));};['getUserMedia','getDisplayMedia','enumerateDevices'].forEach(function(k){try{if(k in m||typeof m[k]!=='undefined')__olfactOverride(m,k,deny);}catch(e){}});")
        append("try{var md=Object.getPrototypeOf(m);if(md){['getUserMedia','getDisplayMedia','enumerateDevices'].forEach(function(k){try{var d=Object.getOwnPropertyDescriptor(md,k);if(d&&d.get)__olfactOverride(md,k,function(){return deny;});}catch(e){}});}}catch(e){}}")
        append("}catch(e){}")
        append("try{['getUserMedia','webkitGetUserMedia','mozGetUserMedia','msGetUserMedia'].forEach(function(k){if(k in n)__olfactOverride(n,k,undefined);});}catch(e){}")
        append("}catch(e){}}")
        append("function __olfactHarden(w){if(!w)return;try{if(w.")
        append(FLAG)
        append(")return;try{w.")
        append(FLAG)
        append("=true;}catch(e){}}catch(e){}")
        append("__olfactNames.forEach(function(k){try{if(k in w){Object.defineProperty(w,k,{value:undefined,configurable:false,writable:false});}}catch(e){try{w[k]=undefined;}catch(x){}}});")
        append("__olfactDenyMedia(w);")
        // iframe：包装 contentWindow getter，并对已存在的 frames 逐个处理。
        append("try{var p=w.HTMLIFrameElement&&w.HTMLIFrameElement.prototype;if(p){var d=Object.getOwnPropertyDescriptor(p,'contentWindow');")
        append("if(d&&d.get&&!d.get.__olfactWebrtcWrapped){var g=d.get;var wrapped=function(){var c=g.call(this);try{__olfactHarden(c);}catch(e){}return c;};wrapped.__olfactWebrtcWrapped=true;")
        append("try{Object.defineProperty(p,'contentWindow',{get:wrapped,configurable:d.configurable,enumerable:d.enumerable});}catch(e){}}}}catch(e){}")
        append("try{for(var i=0;i<w.frames.length;i++){try{__olfactHarden(w.frames[i]);}catch(e){}}}catch(e){}")
        append("}")
        append("__olfactHarden(window);")
        append("})();")
    }
}
