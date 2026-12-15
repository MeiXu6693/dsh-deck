package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.core.workspace.NioFdSys
import com.meixu6693.dshdeck.core.workspace.WorkspaceFileGate

/** JVM 测试里的关口(按路径的近似;手机上是 AndroidFdSys.gate)。 */
internal val JVM_GATE = WorkspaceFileGate(NioFdSys)
