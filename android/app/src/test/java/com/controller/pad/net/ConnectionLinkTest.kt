package com.controller.pad.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionLinkTest {
    @Test
    fun parsesLaptopQrAndTriesTetheringFirst() {
        assertEquals(
            ConnectionLink(listOf("192.168.137.1", "192.168.1.42"), 29870, "DESKTOP-PC"),
            ConnectionLink.parse("controller://connect?h=192.168.1.42,192.168.137.1&p=29870&n=DESKTOP-PC"),
        )
    }

    @Test
    fun decodesParametersAndKeepsUniqueValidAddresses() {
        assertEquals(
            ConnectionLink(listOf("10.0.0.12", "10.0.0.14"), 31000, "Maniteja's PC & Desk"),
            ConnectionLink.parse(
                "controller://connect?h=host%2C10.0.0.12%2C10.0.0.12%2C256.0.0.1%2C10.0.0.14" +
                    "&p=31000&n=Maniteja%27s+PC+%26+Desk",
            ),
        )
    }

    @Test
    fun defaultsPortForMissingOrInvalidValues() {
        val base = "controller://connect?h=10.0.0.2"
        val expected = ConnectionLink(listOf("10.0.0.2"), Protocol.INPUT_PORT, null)
        for (suffix in listOf("", "&p=0", "&p=65536", "&p=bogus")) {
            assertEquals(expected, ConnectionLink.parse(base + suffix))
        }
    }

    @Test
    fun rejectsMalformedOrUnrelatedLinks() {
        for (uri in listOf(
            "https://connect?h=10.0.0.2",
            "controller://settings?h=10.0.0.2",
            "controller://connect?n=PC",
            "controller://connect?h=%zz",
            "controller://connect?h=999.0.0.1,10.0.0,10.0.0.01",
        )) {
            assertNull(uri, ConnectionLink.parse(uri))
        }
    }
}
