package com.example.appjardin.viewmodel

import com.example.appjardin.data.local.PlantEntity
import com.example.appjardin.model.Config
import com.example.appjardin.model.Telemetry
import com.example.appjardin.model.canRequestPump
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IrrigationV8Test {
    @Test
    fun sendsLatestSelectedThresholdsOnChangeEditAndReconnect() = runBlocking {
        val first = PlantEntity(1, "Primera", 30, 50, 75)
        val second = PlantEntity(2, "Segunda", 40, 60, 80)
        val plant = MutableStateFlow<PlantEntity?>(first)
        val session = MutableStateFlow<Long?>(null)
        val mode = MutableStateFlow(ConnectionMode.CONNECTED)
        val updates = Channel<IrrigationConfigUpdate?>(Channel.UNLIMITED)
        val observer = launch { irrigationConfigUpdates(plant, session, mode).collect { updates.send(it) } }

        suspend fun next() = withTimeout(3000) { updates.receive() }
        try {
            assertNull(next())
            session.value = 1L
            assertEquals(IrrigationConfigUpdate(1, 1, Config(30, 50, 75)), next())
            plant.value = second
            assertEquals(IrrigationConfigUpdate(1, 2, Config(40, 60, 80)), next())

            plant.value = second.copy(humedadMinima = 45, humedadBuena = 65, humedadExceso = 85)
            val edited = next()
            assertEquals(IrrigationConfigUpdate(1, 2, Config(45, 65, 85)), edited)
            val json = JsonParser.parseString(Gson().toJson(edited!!.config))
            assertEquals(JsonParser.parseString("""{"humedadMinima":45,"humedadBuena":65,"humedadExceso":85}"""), json)

            session.value = null
            assertNull(next())
            session.value = 2L
            assertEquals(edited.copy(session = 2), next())
            mode.value = ConnectionMode.OFFLINE
            assertNull(next())
        } finally {
            observer.cancel()
        }
    }

    @Test
    fun manualStartRequiresExplicitSafeTelemetryAndSelectedPlant() {
        val ready = Telemetry(humedad = 50f, bomba = false, sensorSueloOk = true, configOk = true, exceso = false)
        assertTrue(ready.canRequestPump(true, 80))
        assertTrue(ready.copy(humedad = 80f).canRequestPump(true, 80))
        assertFalse(ready.copy(humedad = 80.1f).canRequestPump(true, 80))
        assertFalse(ready.canRequestPump(true, null))
        for (invalid in listOf(
            ready.copy(bomba = null), ready.copy(bomba = true), ready.copy(humedad = null),
            ready.copy(humedad = Float.NaN), ready.copy(humedad = -1f), ready.copy(humedad = 101f),
            ready.copy(sensorSueloOk = false), ready.copy(sensorSueloOk = null),
            ready.copy(configOk = false), ready.copy(configOk = null),
            ready.copy(exceso = true), ready.copy(exceso = null)
        )) assertFalse(invalid.canRequestPump(true, 80))
    }

    @Test
    fun manualStopRemainsAvailableWhenStartIsBlocked() {
        val active = Telemetry(bomba = true, sensorSueloOk = false, configOk = false, exceso = true)
        assertTrue(active.canRequestPump(false, null))
        assertFalse(active.copy(bomba = false).canRequestPump(false, null))
        assertFalse(active.copy(bomba = null).canRequestPump(false, null))
    }
}
