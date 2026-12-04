package com.example.appjardin.ui.screens

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.appjardin.model.Telemetry
import com.example.appjardin.model.canRequestPump
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class IrrigationControlTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun firmwareStateChangesOnlyUpdateSwitchAndUserCanStillStop() {
        val available = Telemetry(humedad = 25f, bomba = false, sensorSueloOk = true, configOk = true, exceso = false)
        val live = mutableStateOf<Telemetry?>(available)
        val pending = mutableStateOf<Boolean?>(null)
        val userRequests = mutableListOf<Boolean>()
        compose.setContent {
            MaterialTheme {
                val telemetry = live.value
                val pump = telemetry?.bomba
                ActuatorRow(Icons.Default.WaterDrop, "Regar planta", pump,
                    pending.value == null && telemetry?.canRequestPump(pump == false, 80) == true,
                    pending.value, userRequests::add)
            }
        }

        val switch = compose.onNodeWithContentDescription("Regar planta")
        switch.assertIsOff().assertIsEnabled()
        compose.runOnIdle { live.value = available.copy(bomba = true) }
        switch.assertIsOn().assertIsEnabled()
        compose.runOnIdle { live.value = available.copy(humedad = 60f, bomba = false) }
        switch.assertIsOff().assertIsEnabled()
        compose.runOnIdle { assertEquals(emptyList<Boolean>(), userRequests) }

        switch.performClick()
        compose.runOnIdle {
            assertEquals(listOf(true), userRequests)
            pending.value = true
        }
        switch.assertIsOff().assertIsNotEnabled()
        compose.runOnIdle {
            pending.value = null
            live.value = Telemetry(bomba = true, sensorSueloOk = false, configOk = false, exceso = true)
        }
        switch.assertIsOn().assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(listOf(true, false), userRequests)
            live.value = null
        }
        switch.assertIsOff().assertIsNotEnabled()
    }
}
