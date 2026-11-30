package com.meixu6693.dshdeck.about

import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.i18n.tr
import java.net.URLEncoder

/** Deck 对外的地址都在这里:仓库、问题、检查更新用的两个来源。换地址只改这一处。 */
object DeckLinks {
    const val REPO = "https://github.com/MeiXu6693/dsh-deck"
    const val REPO_LABEL = "github.com/MeiXu6693/dsh-deck"
    const val README = "$REPO#readme"
    const val HARNESS_REPO = "https://github.com/MeiXu6693/dsh-deck"
    val RELEASES = if (BuildConfig.HARNESS_PRODUCT) "$HARNESS_REPO/releases" else "$REPO/releases"
    const val NEW_ISSUE = "$REPO/issues/new"
    const val X = "https://x.com/MeiXu6693"
    const val X_HANDLE = "@MeiXu6693"
    /** 检查更新只问 GitHub 发布页(不登录,每小时有次数限制)。 */
    val LATEST_RELEASE_API = if (BuildConfig.HARNESS_PRODUCT) {
        "https://api.github.com/repos/MeiXu6693/dsh-deck/releases/latest"
    } else "https://api.github.com/repos/MeiXu6693/dsh-deck/releases/latest"

    /** 反馈时预先填进问题模板的设备与版本信息。 */
    data class Device(
        val manufacturer: String,
        val model: String,
        val androidRelease: String,
        val sdk: Int,
        val versionName: String,
        val build: String,
    )

    /** 预先填好的问题正文:机型、安卓版本、Deck 版本三行,下面留空几段给用户写。 */
    fun issueBody(d: Device): String {
        val model = if (d.model.startsWith(d.manufacturer, ignoreCase = true)) d.model else "${d.manufacturer} ${d.model}"
        return buildString {
            append(tr(R.string.issue_body, model.trim(), d.androidRelease, d.sdk, d.versionName, d.build))
        }
    }

    /** 新建问题的地址,标题留空、正文预先填好;参数按 URL 编码(空格写成 %20)。 */
    fun issueUrl(d: Device): String = "$NEW_ISSUE?title=&body=${encode(issueBody(d))}"

    private fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
