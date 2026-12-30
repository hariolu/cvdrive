package com.cvapp.drive.vehicle

import com.cvapp.drive.alert.Rule
import com.cvapp.drive.ui.TripPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class VehicleTest {
    /** The table the app ships, as tools/wmi.py wrote it. */
    private val decoder = VinDecoder(File("src/main/assets/vehicles/wmi.json").readText())

    // Made-up VINs with real manufacturer codes and year letters; the serials are zeros.
    @Test fun makeAndYearFromTheVin() {
        assertEquals("Nissan", decoder.make("1N6AD0EV0JN000000"))
        assertEquals(2018, VinDecoder.year("1N6AD0EV0JN000000"))
        assertEquals("Ford", decoder.make("1FTFW1ET0DF000000"))
        assertEquals(2013, VinDecoder.year("1FTFW1ET0DF000000"))
        assertEquals("BMW", decoder.make("WBAJA7C50KG000000"))
        assertEquals("Tesla", decoder.make("5YJ3E1EA0KF000000"))
        assertEquals("Lexus", decoder.make("JTHBA1D20G5000000"))
    }

    @Test fun theSeventhCharacterTellsTheThirtyYearCyclesApart() {
        // North America: a digit in the 7th place is 1980–2009, a letter 2010–2039.
        assertEquals(1988, VinDecoder.year("1G1JC1110JJ000000"))
        assertEquals(2018, VinDecoder.year("1G1JC1A10JJ000000"))
        // Elsewhere the later year unless it is in the future.
        assertEquals(2019, VinDecoder.year("WBAJA7C50KG000000", thisYear = 2026))
        assertEquals(1989, VinDecoder.year("WBAJA7C50KG000000", thisYear = 2017))
    }

    @Test fun anInvalidVinSaysNothing() {
        assertFalse(VinDecoder.valid("1N6AD0EV0JN00000"))
        assertFalse(VinDecoder.valid("1N6AD0EV0JN00000O"))
        assertNull(VinDecoder.year("short"))
        assertEquals("", decoder.make("ZZZ00000000000000"))
    }

    @Test fun makesAreWrittenAsTheyWriteThemselves() {
        assertEquals("Nissan", VinDecoder.tidy("NISSAN"))
        assertEquals("Mercedes-Benz", VinDecoder.tidy("MERCEDES-BENZ"))
        assertEquals("BMW", VinDecoder.tidy("BMW"))
        assertEquals("Ram", VinDecoder.tidy("RAM"))
        assertEquals("Land Rover", VinDecoder.tidy("LAND ROVER"))
    }

    @Test fun defaultsFollowTheMake() {
        val nissan = Defaults.of("Nissan", "Gasoline")
        assertEquals(230.0, nissan.line(Rule.COOLANT), 0.0)
        assertEquals(12.5, nissan.line(Rule.CHARGING), 0.0)
        assertEquals(15.0, nissan.line(Rule.FUEL), 0.0)
        assertEquals(240.0, Defaults.of("BMW", "").coolantF, 0.0)
        assertEquals(12.2, Defaults.of("Ford", "").chargeV, 0.0)
        assertEquals("most vehicles", Defaults.of("", "").source)
        val ev = Defaults.of("Tesla", "Electric")
        assertFalse(ev.on(Rule.COOLANT))
        assertFalse(ev.on(Rule.CHARGING))
        assertTrue(Defaults.of("Toyota", "Electric, Gasoline").on(Rule.COOLANT))
    }

    @Test fun nhtsasAnswerIsRead() {
        val text = """{"Results":[{"Make":"NISSAN","Model":"Frontier","ModelYear":"2018","DisplacementL":"3.954",
            "EngineConfiguration":"V-Shaped","EngineCylinders":"6","FuelTypePrimary":"Gasoline"}]}"""
        val found = Lookup.parse(text)!!
        assertEquals("Nissan", found.make)
        assertEquals("Frontier", found.model)
        assertEquals(2018, found.year)
        assertEquals("4.0L V6", found.engine)
        assertEquals("Gasoline", found.fuel)
        assertNull(Lookup.parse("""{"Results":[{"Make":""}]}"""))
        assertEquals("2.5L H4", Lookup.engine("2.5", "Horizontally opposed (boxer)", "4"))
        assertEquals("2.0L I4", Lookup.engine("2.0", "In-Line", "4"))
        assertEquals("", Lookup.engine("", "", ""))
    }

    @Test fun aVehicleKeepsEverythingThroughItsJson() {
        val v = Vehicle("v1").apply {
            name = "Truck"; make = "Nissan"; model = "Frontier"; year = 2018; vin = "1N6AD0EV0JN000000"
            adapterAddress = "AA:BB:CC:DD:EE:FF"; adapterName = "VEEPEAK"; associationId = 7; protocol = "6"
            limits["coolant"] = Limit(true, 235.0, custom = true)
            codesOn = false; knownCodes = setOf("P0171"); typed += "name"; lookedUp = vin
        }
        val back = Vehicle.listFromJson(Vehicle.listToJson(listOf(v))).single()
        assertEquals("Truck", back.title)
        assertEquals("2018 Nissan Frontier", back.described)
        assertEquals("AA:BB:CC:DD:EE:FF", back.adapterAddress)
        assertEquals(7, back.associationId)
        assertEquals("6", back.protocol)
        assertEquals(Limit(true, 235.0, true), back.limits["coolant"])
        assertFalse(back.codesOn)
        assertEquals(setOf("P0171"), back.knownCodes)
        assertEquals(setOf("name"), back.typed)
        assertTrue(back.hasAdapter)
        assertEquals("My vehicle", Vehicle("v2").title)
        assertFalse(Vehicle("v2").hasAdapter)
    }

    @Test fun thePlayersClock() {
        assertEquals("0:00", TripPlayer.clock(0.0))
        assertEquals("4:05", TripPlayer.clock(245.0))
        assertEquals("1:02:09", TripPlayer.clock(3729.0))
    }
}
