package com.example.appjardin.ui.screens

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.appjardin.R
import com.example.appjardin.model.HumidifierOperation
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class HumidifierControlTest {
    @get:Rule val compose = createComposeRule()

    @Test fun syncNeedsConfirmationAndRecompositionDoesNotRepeatIt() {
        val state = mutableStateOf(-1)
        val pending = mutableStateOf<HumidifierOperation?>(null)
        val error = mutableStateOf<Int?>(null)
        var calls = 0
        compose.setContent {
            MaterialTheme {
                HumidifierControl(state.value, false, pending.value, error.value, {},
                    onSynchronize = { calls++; pending.value = HumidifierOperation.SYNC })
            }
        }
        val switch = compose.onNodeWithContentDescription("Refrescar planta")
        switch.assertIsNotEnabled().assertIsOff()
        compose.onNodeWithText("Sincronizar").performClick()
        compose.onNodeWithText("Cancelar").performClick()
        compose.runOnIdle { assertEquals(0, calls) }
        compose.onNodeWithText("Sincronizar").performClick()
        compose.onNodeWithText("Está apagado").performClick()
        compose.onNodeWithText("Sincronizando…").assertIsDisplayed()
        compose.onNodeWithText("Sincronizar").assertDoesNotExist()
        switch.assertIsNotEnabled().assertIsOff()
        compose.runOnIdle {
            pending.value = null
            error.value = R.string.humidifier_timeout
        }
        compose.onNodeWithText("Sincronizar").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, calls)
            state.value = 0
            error.value = null
        }
        switch.assertIsEnabled().assertIsOff()
    }

    @Test fun transitionAndMissingTelemetryBlockSwitch() {
        val state = mutableStateOf<Int?>(1)
        val busy = mutableStateOf<Boolean?>(true)
        val toggles = mutableListOf<Boolean>()
        compose.setContent {
            MaterialTheme { HumidifierControl(state.value, busy.value, null, null, { toggles.add(it) }, {}) }
        }
        val switch = compose.onNodeWithContentDescription("Refrescar planta")
        switch.assertIsOn().assertIsNotEnabled()
        compose.runOnIdle { busy.value = false }
        switch.assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(listOf(false), toggles)
            state.value = 0
        }
        switch.assertIsOff().performClick()
        compose.runOnIdle {
            assertEquals(listOf(false, true), toggles)
            state.value = null
            busy.value = null
        }
        switch.assertIsNotEnabled().assertIsOff()
        compose.onNodeWithText("Sincronizar").assertDoesNotExist()
    }
}
