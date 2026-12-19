package cn.olfact.core.api

/**
 * 一条 UserScript（油猴脚本）的界面视图。[matches] 是「scheme://host/path」匹配串，支持 * 通配。
 *
 * 与 B4 的 `cn.olfact.core.script.UserScript` 是**两套模型**：那边是完整元数据
 * （namespace/runAt/grants/…），这里是设置页只需要的最小集。映射在 app 的
 * `ModuleBackends.ScriptAdapter` 里做，避免 UI 依赖 core 内部实现。
 */
data class UserScript(
    val id: String,
    val name: String,
    val version: String = "1.0",
    val matches: List<String> = emptyList(),
    /** `@description`，脚本库搜索与编辑弹窗展示用；列表页不读正文。 */
    val description: String = "",
    /** `@grant` 声明（只做权限提示，不逐项限权）。 */
    val grants: List<String> = emptyList(),
    /** `@require` 依赖 URL（按声明顺序）；脚本页展示「依赖」状态用。 */
    val requires: List<String> = emptyList(),
    /** `@resource` 资源 URL（按声明顺序）。 */
    val resources: List<String> = emptyList(),
    /** 安装来源（`.user.js` 直链或页面地址），搜索「来源域名」用。 */
    val sourceUrl: String = "",
    val enabled: Boolean = true,
    val code: String = "",
    val runAtStart: Boolean = false,
    /** 不透明的无损元数据快照，由仓库实现填充；删除撤销时原样交回 [restore]。 */
    val coreSnapshot: String = "",
    /** 完整 `@include` 规则（注入端与 `@match` 一起判定，不只看 [matches]）。 */
    val includes: List<String> = emptyList(),
    /** 完整 `@exclude` 规则；命中即不注入。 */
    val excludes: List<String> = emptyList(),
    /** 完整 `@run-at` 展示值；空串表示旧调用方未提供，不覆盖仓库里的调度阶段。 */
    val runAt: String = ""
)

/** 脚本管理面板的数据源。 */
interface ScriptStore {
    fun all(): List<UserScript>

    /**
     * 脚本数量。首页统计只要个数，不应该为此把每个脚本体都从磁盘读出来
     * （[all] 会读 code）；有轻量实现的模块覆盖它即可。
     */
    fun count(): Int = all().size

    /**
     * 单个脚本的正文。列表页只用元数据（[all] 现在不再带 code），
     * 编辑器 / 删除撤销按 id 取正文，避免为了渲染列表把几 MB 脚本读进内存。
     */
    fun code(id: String): String? = all().firstOrNull { it.id == id }?.code

    fun save(script: UserScript)
    /** 恢复 [all] 返回的快照（包括未展示的元数据）；默认退化为普通保存。 */
    fun restore(snapshot: UserScript) {
        save(snapshot)
    }
    fun remove(id: String)
    fun setEnabled(id: String, enabled: Boolean)

    /**
     * 从 `.user.js` 直链下载并安装（GreasyFork 等）。
     * 默认实现只回报「不支持」，有网络能力的实现负责下载、解析与落盘。
     */
    fun installFromUrl(url: String, onDone: (Boolean, String) -> Unit) {
        onDone(false, "当前版本不支持从网址安装")
    }
}
