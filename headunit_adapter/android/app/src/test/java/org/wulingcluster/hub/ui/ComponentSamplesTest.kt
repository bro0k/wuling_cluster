package org.wulingcluster.hub.ui

import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.StandardVehicleState

class ComponentSamplesTest {
    @Test
    fun eq100PreviewDoesNotInheritHybridDefaults() {
        assertTrue("EQ100" in ComponentSamples.models)
        val s = ComponentSamples.vehicle(StandardVehicleState(hevOdoKm = 12600L), "EQ100", "N", 2, 0xffff)
        assertEquals("EV", s.powertrain)
        assertEquals(0, s.powertrainCode)
        assertEquals(0, s.fuelRangeKm)
        assertEquals(0, s.fuelBars)
        assertEquals(0L, s.hevOdoKm)
        assertNull(s.avgFuelRaw)
        assertEquals(0xb7ef, s.carBodyWord)
        assertEquals(3, s.faultPopupId)
    }
}
