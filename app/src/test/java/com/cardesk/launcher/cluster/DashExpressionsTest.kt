package com.cardesk.launcher.cluster

import org.junit.Assert.assertEquals
import org.junit.Test

class DashExpressionsTest {
    @Test fun bindingAndCycle() {
        val e = DashExpressions()
        e.values = mapOf("v" to -12, "t" to "2", "gear" to "D")
        assertEquals("D 12.0", e.expand("{{gear}} {{clamp(abs(min(0,v)),0,60)}}"))
        val code = "if(gear == 'D' && cycle(t,4) == 0, '左' + gear, !notEmpty(missing) ? '右' : '')"
        assertEquals("左D", e.evaluate(code))
        e.time = 2000
        assertEquals("右", e.evaluate(code))
        assertEquals("--", e.expand("{{missing}}"))
        assertEquals(true, e.evaluate("1 + 2 * 3 == 7 || missing"))
    }
}
