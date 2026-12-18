package io.zer0.muse.proactive

import io.zer0.common.AppJson
import io.zer0.muse.data.assistant.ProactiveDeliverySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProactiveAssistantNotificationSettingsTest {
    @Test fun oldChoiceRemainsDefaultAndNewChoicesStayWithEachAssistantAfterReload() {
        val old = AppJson.decodeFromString(ProactiveDeliverySettings.serializer(), """{"notifications":false}""")
        assertFalse(old.notificationsFor("first"))
        assertFalse(old.notificationsFor("second"))

        val saved = old.copy(notificationsByAssistant = mapOf("first" to true))
        val restored = AppJson.decodeFromString(
            ProactiveDeliverySettings.serializer(),
            AppJson.encodeToString(ProactiveDeliverySettings.serializer(), saved),
        )
        assertTrue(restored.forAssistant("first").notifications)
        assertFalse(restored.forAssistant("second").notifications)
        val switched = restored.copy(notificationsByAssistant = restored.notificationsByAssistant + ("second" to true))
        assertEquals(restored.forAssistant("first"), switched.forAssistant("first"))
    }
}
