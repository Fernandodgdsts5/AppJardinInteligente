package com.example.appjardin.model

import com.example.appjardin.ui.screens.formatEnvironmentalValue
import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class TelemetryContractTest {
    private val gson = Gson()

    @Test fun missingAndNullFieldsRemainUnknown() {
        val missing = gson.fromJson("{}", Telemetry::class.java)
        assertNull(missing.humedad)
        assertNull(missing.bomba)
        assertNull(missing.humidificadorState)
        assertNull(missing.sensorSueloOk)
        val explicit = gson.fromJson("""{"humedad":null,"tempAmbiente":null,"humAmbiente":null}""", Telemetry::class.java)
        assertNull(explicit.humedad)
        assertNull(explicit.tempAmbiente)
        assertNull(explicit.humAmbiente)
    }

    @Test fun firmwareFieldsDeserialize() {
        val value = gson.fromJson("""{"humedad":52.5,"bomba":true,"conectado":true,"exceso":false,"tempAmbiente":30.0,"humAmbiente":65.0,"humidificadorState":2,"sensorDhtOk":true,"sensorSueloOk":true,"configOk":true,"humidificadorBusy":false}""", Telemetry::class.java)
        assertEquals(52.5f, value.humedad!!, 0.001f)
        assertEquals(30f, value.tempAmbiente!!, 0.001f)
        assertEquals(65f, value.humAmbiente!!, 0.001f)
        assertEquals(true, value.bomba)
        assertEquals(2, value.humidificadorState)
        assertEquals(false, value.humidificadorBusy)
    }

    @Test fun observedAndValidFramesProduceExpectedReadings() {
        val valid = gson.fromJson("""{"humedad":65.0,"bomba":false,"conectado":true,"exceso":false,"tempAmbiente":26.4,"humAmbiente":55.0,"humidificadorState":0,"sensorDhtOk":true,"sensorSueloOk":true,"configOk":true,"humidificadorBusy":false}""", Telemetry::class.java)
        val observed = gson.fromJson("""{"humedad":null,"bomba":false,"conectado":false,"exceso":false,"tempAmbiente":null,"humAmbiente":null,"humidificadorState":-1,"sensorDhtOk":false,"sensorSueloOk":false,"configOk":false,"humidificadorBusy":false}""", Telemetry::class.java)
        val temperature = sensorReading(valid.tempAmbiente, valid.sensorDhtOk, -40f..80f).value
        assertEquals(TemperatureBand.NORMAL, temperatureBand(temperature))
        assertEquals(26.4f, temperature!!, 0.001f)
        assertEquals("55 %", formatEnvironmentalValue(sensorReading(valid.humAmbiente, valid.sensorDhtOk, 0f..100f).value, "%"))
        assertEquals(65f, sensorReading(valid.humedad, valid.sensorSueloOk, 0f..100f).value!!, 0.001f)
        assertNull(sensorReading(observed.humedad, observed.sensorSueloOk, 0f..100f).value)
        assertEquals("-- °C", formatEnvironmentalValue(sensorReading(observed.tempAmbiente, observed.sensorDhtOk, -40f..80f).value, "°C"))
        assertEquals("-- %", formatEnvironmentalValue(sensorReading(observed.humAmbiente, observed.sensorDhtOk, 0f..100f).value, "%"))
        assertEquals(-1, observed.humidificadorState)
        assertEquals(false, observed.configOk)
    }

    @Test fun distinguishesMissingInvalidAndUnavailableMeasurements() {
        val range = 0f..100f
        assertEquals("0 %", formatEnvironmentalValue(sensorReading(0f, true, range).value, "%"))
        assertEquals("100 %", formatEnvironmentalValue(sensorReading(100f, true, range).value, "%"))
        assertEquals("invalid measurement", sensorReading(101f, true, range).status)
        assertEquals("invalid measurement", sensorReading(Float.NaN, true, range).status)
        assertEquals("sensor unavailable", sensorReading(55f, false, range).status)
        assertEquals("sensor flag missing", sensorReading(55f, null, range).status)
        assertEquals("measurement missing", sensorReading(null, true, range).status)
    }

    @Test fun temperatureBoundariesAndInvalidValues() {
        assertEquals(TemperatureBand.COLD, temperatureBand(24.9f))
        assertEquals(TemperatureBand.NORMAL, temperatureBand(25f))
        assertEquals(TemperatureBand.NORMAL, temperatureBand(30f))
        assertEquals(TemperatureBand.HOT, temperatureBand(30.1f))
        assertEquals(TemperatureBand.UNKNOWN, temperatureBand(null))
        assertEquals(TemperatureBand.UNKNOWN, temperatureBand(Float.NaN))
        assertEquals(TemperatureBand.UNKNOWN, temperatureBand(81f))
    }
}
