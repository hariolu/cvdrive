package com.cvapp.drive.vehicle

import com.cvapp.drive.alert.Rule

/*
 * The alert limits a vehicle starts with, by its make and fuel. No public database
 * gives warning temperatures or charging voltages by model, so these are the usual
 * figures for each family of engines, chosen to stay quiet in normal driving and
 * speak when something is wrong; every one can be changed on the vehicle's page.
 *
 * Coolant: most engines run 195–220 °F with the fan in around 210 °F, so 230 °F is
 * past normal. German makes run hotter on purpose (map-controlled thermostats, up
 * to about 230 °F at light load), and American trucks run warm towing: their line is
 * higher so a hot summer climb does not ring.
 *
 * Charging: an alternator holds 13.5–14.7 V. "Smart charging" (Ford, GM, the German
 * makes, Jaguar Land Rover, Volvo) lets it rest near the battery's own 12.5–12.8 V
 * to save fuel, so for those only a battery being drained, under 12.2 V, is a fault.
 * Measured on a 2018 Nissan Frontier: 13.0 V charging, under 12.7 V on the battery.
 *
 * An electric vehicle has no coolant or fuel reading of this kind and no alternator.
 */
object Defaults {
    data class Set(val coolantF: Double, val chargeV: Double, val fuelPct: Double, val source: String,
                   val coolant: Boolean = true, val charging: Boolean = true, val fuel: Boolean = true) {
        fun line(rule: Rule): Double = when (rule) {
            Rule.COOLANT -> coolantF
            Rule.CHARGING -> chargeV
            Rule.FUEL -> fuelPct
        }

        fun on(rule: Rule): Boolean = when (rule) {
            Rule.COOLANT -> coolant
            Rule.CHARGING -> charging
            Rule.FUEL -> fuel
        }
    }

    private class Family(val makes: kotlin.collections.Set<String>, val coolantF: Double, val chargeV: Double)

    private val FAMILIES = listOf(
        Family(setOf("BMW", "MINI", "ROLLS-ROYCE"), 240.0, 12.2),
        Family(setOf("VOLKSWAGEN", "AUDI", "PORSCHE", "BENTLEY", "LAMBORGHINI"), 240.0, 12.2),
        Family(setOf("MERCEDES-BENZ", "SMART", "MAYBACH"), 240.0, 12.2),
        Family(setOf("FORD", "LINCOLN", "MERCURY"), 235.0, 12.2),
        Family(setOf("CHEVROLET", "GMC", "CADILLAC", "BUICK", "PONTIAC", "SATURN", "HUMMER", "OLDSMOBILE"), 235.0, 12.2),
        Family(setOf("DODGE", "RAM", "JEEP", "CHRYSLER", "PLYMOUTH", "FIAT", "ALFA ROMEO", "MASERATI"), 235.0, 12.5),
        Family(setOf("JAGUAR", "LAND ROVER", "VOLVO", "POLESTAR"), 235.0, 12.2),
    )

    /** The limits for a make (as the VIN gives it) and NHTSA's fuel type. */
    fun of(make: String, fuel: String): Set {
        val m = make.trim().uppercase()
        val f = fuel.lowercase()
        if ("electric" in f && "hybrid" !in f && "gasoline" !in f) {
            return Set(Rule.COOLANT.default, Rule.CHARGING.default, Rule.FUEL.default, "electric vehicles",
                coolant = false, charging = false, fuel = false)
        }
        val family = FAMILIES.firstOrNull { m in it.makes }
        val source = when {
            m.isEmpty() -> "most vehicles"
            else -> VinDecoder.tidy(make)
        }
        return if (family != null) Set(family.coolantF, family.chargeV, Rule.FUEL.default, source)
        else Set(Rule.COOLANT.default, Rule.CHARGING.default, Rule.FUEL.default, source)
    }
}
