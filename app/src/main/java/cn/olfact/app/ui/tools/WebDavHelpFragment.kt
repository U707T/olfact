package cn.olfact.app.ui.tools

import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.app.databinding.FragmentPageBinding
import cn.olfact.app.nav.Nav
import cn.olfact.core.uikit.dpF

/**
 * WebDAV 使用说明页（P2-9 / H8，原版 docs/refs/12 的「使用说明」）。
 *
 * 只讲真实行为：怎么填地址/账号、备份间隔与文件标识的作用、失败怎么办、备份包里有什么。
 * 不写实现细节，也不承诺服务端支持能力（例如 MOVE 不支持时会退回直接覆盖写入）。
 */
class WebDavHelpFragment : Fragment(R.layout.fragment_page) {

    private var binding: FragmentPageBinding? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentPageBinding.bind(view)
        binding = b
        b.header.title = "使用说明"
        b.header.onBack = { Nav.pop() }
        val ctx = requireContext()
        b.content.addView(TextView(ctx).apply {
            text = HELP
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_primary))
            setLineSpacing(ctx.dpF(3f).toFloat(), 1.45f)
            setPadding(0, ctx.dpF(8f), 0, ctx.dpF(28f))
            setTextIsSelectable(true)
        })
    }

    override fun onDestroyView() {
        binding = null
        super.onDestroyView()
    }

    companion object {
        fun newInstance() = WebDavHelpFragment()

        private val HELP = """
            WebDAV 备份可以把书签、历史、收藏、设置、脚本与拦截规则同步到你自己的网盘/服务器，不经过本应用的中转。

            一、填写地址与账号
            1. 在「服务器」里填 WebDAV 根地址或目标目录地址，例如坚果云的
               https://dav.jianguoyun.com/dav/
               应用会自动在下面创建 olfact 子目录存放备份，不会动你其它的文件。
            2. 账号填登录 WebDAV 的用户名；密码填**应用专用密码**（坚果云、Nextcloud 等都需要单独生成）。
               密码在落盘前会用系统 Keystore 加密；换设备后需要重新填写。
            3. 填完点「测试连接」：成功会提示 WebDAV 连接成功；失败会给出原因（地址/账号/权限/网络）。

            二、备份文件标识
            备份文件名形如 olfact-backup-<标识>-20261219-221500000.zip。
            标识用于区分不同设备或不同用途（例如 phone / pad / work），同一目录里多台设备各自备份时不会互相覆盖，
            也便于在「从 WebDAV 恢复」时认出哪一份是自己的。标识只允许字母、数字、横线与下划线，留空则不带标识。

            三、备份间隔
            可选关闭 / 每 12 小时 / 每天 / 每周。自动备份由系统任务调度，需要网络可用才会真正上传；
            失败后会自动重试几次，仍失败则等待下一个周期。备份只保留最近 5 份，旧的会自动清理。

            四、恢复
            点「从 WebDAV 恢复最近备份」会先列出最近一份并让你确认；恢复前会先校验备份包完整性，
            校验不通过不会改动现有数据，同时会先生成一份「恢复前快照」到本地备份目录，方便回退。
            恢复采用「只增不减」合并，设置项会被备份里的值覆盖；恢复完成后如提示需要重新载入，点一下即可。

            五、备份包里有什么
            包含：设置、书签、历史、收藏、脚本、广告订阅与白名单。
            不包含：Cookie、网页缓存、AI API 密钥、WebDAV 密码。换设备后这些需要重新配置。

            六、常见失败
            · 401/403：账号或应用专用密码错误，或该账号没有目标目录的写权限。
            · 404：地址不对（漏了 dav 路径或多了末尾目录）。先只填到服务商给的 WebDAV 根地址试一次。
            · 405：服务器不支持 MOVE 时应用会自动改用直接覆盖写入，一般不影响备份。
            · 网络超时：切换网络后重试；部分网络会拦截第三方 WebDAV 域名。
        """.trimIndent()
    }
}
