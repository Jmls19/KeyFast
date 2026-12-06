package br.com.rotafacil

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class GeoAddressKeyTest {
    @Test
    fun normalizesAccentsAndStreetPrefixes() {
        assertEquals(
            buildDeliveryAddressKey("Rua São José", "120 A", "28610-000"),
            buildDeliveryAddressKey("Sao Jose", "120A", "28610-000")
        )
    }

    @Test
    fun distinguishesSameStreetAndNumberWhenCepDiffers() {
        val first = buildDeliveryAddressKey("Rua das Flores", "25", "28610-000")
        val second = buildDeliveryAddressKey("Rua das Flores", "25", "28615-000")
        assertNotEquals(first, second)
    }

    @Test
    fun keepsLegacyCompatibleIdentityWhenCepIsMissing() {
        assertEquals(
            "das flores|25",
            buildDeliveryAddressKey("Rua das Flores", "25", "")
        )
    }
}
