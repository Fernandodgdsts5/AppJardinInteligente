package com.example.appjardin.model

import com.google.gson.annotations.SerializedName

internal data class TelemetryPosition(val session: Long, val sequence: Long)

internal data class ReceivedTelemetry(val position: TelemetryPosition, val value: Telemetry)

enum class HumidifierOperation(val expectedState: Int, internal val json: String) {
    SYNC(0, """{"accion":"humidificador_sync","estado":0}"""),
    TURN_ON(1, """{"accion":"humidificador_set","nivel":1}"""),
    TURN_OFF(0, """{"accion":"humidificador_off"}""");

    fun canStart(state: Int?, busy: Boolean?): Boolean = busy == false && when (this) {
        SYNC -> state == -1
        TURN_ON -> state == 0
        TURN_OFF -> state != null && state in 1..3
    }
}

internal data class PendingHumidifierOperation(
    val operation: HumidifierOperation,
    val sentAfter: TelemetryPosition
) {
    fun isConfirmedBy(frame: ReceivedTelemetry): Boolean =
        frame.position.session == sentAfter.session &&
            frame.position.sequence > sentAfter.sequence &&
            frame.value.humidificadorBusy == false &&
            frame.value.humidificadorState == operation.expectedState
}

data class Telemetry(
    val humedad: Float? = null,
    val bomba: Boolean? = null,
    val conectado: Boolean? = null,
    val exceso: Boolean? = null,
    val tempAmbiente: Float? = null,
    val humAmbiente: Float? = null,
    val humidificadorState: Int? = null,
    val sensorDhtOk: Boolean? = null,
    val sensorSueloOk: Boolean? = null,
    val configOk: Boolean? = null,
    val humidificadorBusy: Boolean? = null
)

internal data class SensorReading(val value: Float?, val status: String)

internal fun sensorReading(value: Float?, available: Boolean?, range: ClosedFloatingPointRange<Float>): SensorReading =
    when {
        available == false -> SensorReading(null, "sensor unavailable")
        available == null -> SensorReading(null, "sensor flag missing")
        value == null -> SensorReading(null, "measurement missing")
        !value.isFinite() || value !in range -> SensorReading(null, "invalid measurement")
        else -> SensorReading(value, "valid")
    }

enum class TemperatureBand { UNKNOWN, COLD, NORMAL, HOT }

fun temperatureBand(value: Float?): TemperatureBand = when {
    value == null || !value.isFinite() || value !in -40f..80f -> TemperatureBand.UNKNOWN
    value > 30f -> TemperatureBand.HOT
    value >= 25f -> TemperatureBand.NORMAL
    else -> TemperatureBand.COLD
}

data class Config(
    @SerializedName("humedadMinima") val humedadMinima: Int,
    @SerializedName("humedadBuena") val humedadBuena: Int,
    @SerializedName("humedadExceso") val humedadExceso: Int
)

internal fun Telemetry.canRequestPump(turnOn: Boolean, excessThreshold: Int?): Boolean {
    if (!turnOn) return bomba == true
    val soil = sensorReading(humedad, sensorSueloOk, 0f..100f).value
    return bomba == false && configOk == true && exceso == false &&
        soil != null && excessThreshold != null && soil <= excessThreshold
}

data class ActionCommand(
    val accion: String
)

enum class MoistureState {
    NO_PLANT,
    LOW_MOISTURE,
    MEDIUM_MOISTURE,
    GOOD_MOISTURE,
    EXCESS_MOISTURE
}
