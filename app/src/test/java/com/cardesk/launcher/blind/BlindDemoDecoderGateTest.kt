package com.cardesk.launcher.blind

import org.junit.Assert.*
import org.junit.Test

class BlindDemoDecoderGateTest {
    @Test
    fun `running busy and known cleanup allows another owner`() {
        val gate = BlindDemoDecoderGate()
        assertEquals(BlindDemoDecoderGate.Start.Started,gate.tryStart())
        assertEquals(BlindDemoDecoderGate.Start.Busy,gate.tryStart())
        gate.finish(true)
        assertEquals(BlindDemoDecoderGate.Start.Started,gate.tryStart())
        gate.finish(true)
    }

    @Test
    fun `unknown cleanup survives lost dialog and cannot be treated as busy or reset`() {
        val gate = BlindDemoDecoderGate()
        assertEquals(BlindDemoDecoderGate.Start.Started,gate.tryStart())
        gate.finish(false)
        repeat(3) { assertEquals(BlindDemoDecoderGate.Start.CleanupUnconfirmed,gate.tryStart()) }
        assertTrue(runCatching { gate.finish(true) }.isFailure)
        assertEquals(BlindDemoDecoderGate.Start.CleanupUnconfirmed,gate.tryStart())
    }
}
