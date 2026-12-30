package com.meixu6693.dshdeck.core.testing

import com.meixu6693.dshdeck.core.run.record.RunEvent
import com.meixu6693.dshdeck.core.safety.verify.EvidenceLedger
import com.meixu6693.dshdeck.core.screen.observation.ObsKind
import com.meixu6693.dshdeck.core.screen.observation.Observation
import com.meixu6693.dshdeck.core.screen.observation.Place

/** 与正式记录路径一样，先经过账本的脱敏和截短。 */
internal fun observedScreen(atMs: Long, step: Int, app: String?, names: List<String>): RunEvent.Observed {
    val read = Observation(ObsKind.Read, names.joinToString("\n"), source = "phone", place = app?.let { Place.app(it) })
    val entry = checkNotNull(EvidenceLedger().add(read, step, atMs))
    return RunEvent.Observed.of(entry.copy(id = step))
}
