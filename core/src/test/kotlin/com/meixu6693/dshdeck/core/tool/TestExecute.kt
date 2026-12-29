package com.meixu6693.dshdeck.core.tool

import com.meixu6693.dshdeck.core.harness.AndroidUseBounds
import com.meixu6693.dshdeck.core.harness.AndroidUseMetadata
import com.meixu6693.dshdeck.core.harness.PhoneCallAdmission
import com.meixu6693.dshdeck.core.model.Part
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import com.meixu6693.dshdeck.core.testing.phoneDispatcher

/** 测试里直接驱动分发器(测工具本身,不测执行顺序);产品代码只能经执行入口拿到凭证。 */
internal suspend fun ToolDispatcher.execute(call: Part.ToolCall, step: Int? = null, sub: SubActions? = null): ToolExecution =
    execute(call, ActionPass(), step, sub)

/** 测试里按名字问工具的声明(产品代码经本任务的分发器问)。 */
internal fun isWritingTool(name: String, @Suppress("UNUSED_PARAMETER") args: JsonObject): Boolean = phoneDispatcher(FakeScreen()).writesScreen(name)

/** 与 FakeScreen 的显示尺寸、包名一致。受信任窗口信息由调用环境提供。 */
internal suspend fun ToolDispatcher.captureScreen(pixelsOnly: Boolean, app: String = "com.x", width: Int = 1080, height: Int = 2400): ToolExecution {
    val window = AndroidUseMetadata(app, 0, 3, 1, "a", width, height, AndroidUseBounds(0, 0, width, height), "display:3:gen:1")
    return withContext(PhoneCallAdmission("turn", { true }, window, captureWindow = true, captureOnly = pixelsOnly)) {
        execute(Part.ToolCall("capture", "phone_observe", "{}"))
    }
}
