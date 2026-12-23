package cn.olfact.app.data

/**
 * 自动备份排程策略（审计 APP-P1-03）。
 *
 * WebDAV 密码永远不进备份（Keystore 密文绑定原安装）；恢复后 `backup.auto` 与
 * WebDAV 地址会回来、密码却是空的。此时如果照旧按 12 小时/每天排程，WorkManager
 * 每次都会失败，而失败只落在备份页一行 `lastError` 里——用户看到的是「自动备份：每 12 小时」，
 * 实际从未成功。所以：
 *
 * - 恢复设置后若命中「自动备份开 + 地址在 + 密码空」→ 把自动备份置 off，并在恢复结果里说明；
 * - 匿名服务器例外：只允许本机为当前目标明确开启，确认状态不随备份迁移。
 */
object BackupAutoPolicy {

    /** 用户可见的暂停原因（恢复结果 Toast 与备份页「上次结果」共用同一句文案）。 */
    const val MISSING_WEBDAV_PASSWORD = "WebDAV 密码需重新输入，已暂停自动备份"
    const val CONFIRM_ANONYMOUS = "已暂停匿名 WebDAV 自动备份，请确认服务器后重新选择备份间隔"

    /**
     * 是否需要暂停自动备份。
     *
     * @param auto 当前 `backup.auto` 档位（off / twelve / daily / weekly）
     * @param url 当前 WebDAV 地址
     * @param password 解密后的密码；null/空表示本机没有可用密码（含 Keystore 解密失败）
     */
    fun shouldPause(auto: String, url: String, password: String?, username: String? = null,
                    anonymousConfirmed: Boolean = false): Boolean =
        auto != "off" && url.isNotBlank() &&
            if (username != null && username.isBlank()) !anonymousConfirmed else password.isNullOrBlank()
}
