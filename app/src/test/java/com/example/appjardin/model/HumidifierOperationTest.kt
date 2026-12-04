package com.example.appjardin.model

import org.junit.Assert.*
import org.junit.Test

class HumidifierOperationTest {
    @Test fun commandsMatchV7AndOnlyStartFromSupportedStates() {
        val sync = HumidifierOperation.SYNC
        val on = HumidifierOperation.TURN_ON
        val off = HumidifierOperation.TURN_OFF
        assertEquals("""{"accion":"humidificador_sync","estado":0}""", sync.json)
        assertEquals("""{"accion":"humidificador_set","nivel":1}""", on.json)
        assertEquals("""{"accion":"humidificador_off"}""", off.json)
        for (state in listOf(null, -2, -1, 0, 1, 2, 3, 4)) {
            assertEquals(state == -1, sync.canStart(state, false))
            assertEquals(state == 0, on.canStart(state, false))
            assertEquals(state != null && state in 1..3, off.canStart(state, false))
            for (operation in HumidifierOperation.entries) {
                assertFalse(operation.canStart(state, null))
                assertFalse(operation.canStart(state, true))
            }
        }
    }

    @Test fun confirmationRequiresNewStableExactStateInSameSession() {
        for (operation in HumidifierOperation.entries) {
            val pending = PendingHumidifierOperation(operation, TelemetryPosition(5, 10))
            fun frame(state: Int?, busy: Boolean?, session: Long = 5, sequence: Long = 11) =
                ReceivedTelemetry(TelemetryPosition(session, sequence),
                    Telemetry(humidificadorState = state, humidificadorBusy = busy))
            for (state in listOf(null, -1, 0, 1, 2, 3)) {
                assertEquals(state == operation.expectedState, pending.isConfirmedBy(frame(state, false)))
            }
            assertFalse(pending.isConfirmedBy(frame(operation.expectedState, true)))
            assertFalse(pending.isConfirmedBy(frame(operation.expectedState, null)))
            assertFalse(pending.isConfirmedBy(frame(operation.expectedState, false, session = 4)))
            assertFalse(pending.isConfirmedBy(frame(operation.expectedState, false, session = 6)))
            assertFalse(pending.isConfirmedBy(frame(operation.expectedState, false, sequence = 10)))
            assertFalse(pending.isConfirmedBy(frame(operation.expectedState, false, sequence = 9)))
        }
    }
}
