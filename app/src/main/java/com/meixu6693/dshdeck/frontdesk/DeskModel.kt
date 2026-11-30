package com.meixu6693.dshdeck.frontdesk

import android.content.Context
import com.meixu6693.dshdeck.core.model.ChatModel
import com.meixu6693.dshdeck.core.model.ModelRole
import com.meixu6693.dshdeck.settings.ProviderStore
import com.meixu6693.dshdeck.settings.modelFor
import com.meixu6693.dshdeck.voice.model.ThinkModel
import com.meixu6693.dshdeck.voice.model.VoiceModelEnvironment

/**
 * 前台(聊天和通话)用的思考模型:按「通话方式」里选的轻/主模型取;选了轻模型但没配时退回主模型。
 * 两个都没配返回 null,入口据此引导用户先去设置,不静默失败。
 */
fun deskModel(context: Context): ChatModel? {
    val think = VoiceModelEnvironment.get(context).catalog.state.value.selections.think
    val store = ProviderStore.get(context)
    return when (think) {
        ThinkModel.Light -> store.modelFor(ModelRole.Light) ?: store.modelFor(ModelRole.Main)
        ThinkModel.Main -> store.modelFor(ModelRole.Main)
    }
}
