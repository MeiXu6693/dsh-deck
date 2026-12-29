package com.meixu6693.dshdeck.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class TaskStartExtrasTest {
    @Test fun startKeepsOnlySuppliedFields() {
        val extras = TaskService.startExtras("订明早的票", conversationId = "c1", messageId = null).toMap()
        assertEquals("订明早的票", extras[TaskService.EXTRA_GOAL])
        assertEquals("c1", extras[TaskService.EXTRA_CONVERSATION])
        assertFalse(TaskService.EXTRA_MESSAGE_ID in extras)
        val plain = TaskService.startExtras("订票", conversationId = null, messageId = null).toMap()
        assertEquals(mapOf(TaskService.EXTRA_GOAL to "订票"), plain)
        val steer = TaskService.startExtras("换成下午", conversationId = "c1", messageId = "m1").toMap()
        assertEquals("m1", steer[TaskService.EXTRA_MESSAGE_ID])
        assertEquals("c1", steer[TaskService.EXTRA_CONVERSATION])
        assertEquals("换成下午", steer[TaskService.EXTRA_GOAL])
    }
}
