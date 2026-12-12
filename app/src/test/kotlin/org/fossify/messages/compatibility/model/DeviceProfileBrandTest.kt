package org.fossify.messages.compatibility.model

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceProfileBrandTest {
    @Test fun meizuMatchesEitherFieldWithoutGuessingRomVersion() {
        assertEquals(DeviceBrand.MEIZU, identifyDeviceBrand("Meizu", "unknown", "m"))
        assertEquals(DeviceBrand.MEIZU, identifyDeviceBrand("other", "MEIZU", "m"))
        assertEquals("Flyme", DeviceBrand.MEIZU.romFamily())
    }

    @Test fun retainsOtherBrandMappingsAndFallback() {
        assertEquals(DeviceBrand.OPPO, identifyDeviceBrand("OPPO", "", "a"))
        assertEquals(DeviceBrand.VIVO, identifyDeviceBrand("vivo", "", "b"))
        assertEquals(DeviceBrand.IQOO, identifyDeviceBrand("vivo", "iQOO", "b"))
        assertEquals(DeviceBrand.AOSP, identifyDeviceBrand("unknown", "unknown", "other"))
    }
}
