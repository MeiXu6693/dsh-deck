package com.meixu6693.dshdeck.task

import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.BuildConfig

/** 真机测试用:被测 App 进程里那一份任务环境(脚本客户端、评测钩子和屏幕状态)。 */
internal val testTasks: TaskEnvironment
    get() {
        check(BuildConfig.DEBUG && BuildConfig.BUILD_TYPE == "debug") { "Device scripts require a debug build" }
        return TaskEnvironment.of(InstrumentationRegistry.getInstrumentation().targetContext)
    }
