package com.cvapp.drive.vehicle

import android.content.Context
import android.util.Log
import com.cvapp.drive.drive
import kotlin.concurrent.thread

/*
 * Names a vehicle from its VIN: the make and the year at once from the VIN itself,
 * the model, engine and fuel from NHTSA when the phone is online. What was typed by
 * hand stays. The alert limits follow the make by themselves (Prefs.rule, Defaults).
 */
object Garage {
    @Volatile private var decoder: VinDecoder? = null

    fun decoder(context: Context): VinDecoder = decoder
        ?: VinDecoder(context.assets.open("vehicles/wmi.json").bufferedReader().use { it.readText() }).also { decoder = it }

    /** The VIN of [id] was read or changed. */
    fun identify(context: Context, id: String) {
        val prefs = context.drive.prefs
        val d = decoder(context)
        prefs.edit(id) { v ->
            if (!VinDecoder.valid(v.vin)) return@edit
            if (v.lookedUp.isNotEmpty() && v.lookedUp != v.vin) {
                // Another vehicle's VIN behind the same adapter: what was looked up for the old one goes.
                if ("model" !in v.typed) v.model = ""
                v.engine = ""
                v.fuel = ""
                v.lookedUp = ""
            }
            if ("make" !in v.typed) d.make(v.vin).takeIf { it.isNotEmpty() }?.let { v.make = it }
            if ("year" !in v.typed) VinDecoder.year(v.vin)?.let { v.year = it }
        }
        if (prefs.lookupOnline) thread(name = "cvdrive-vin") { lookUp(context, id) }
    }

    /** Asks NHTSA for the model, once per VIN unless [again]. False when there was nothing to ask or no answer. */
    fun lookUp(context: Context, id: String, again: Boolean = false): Boolean {
        val prefs = context.drive.prefs
        val v = prefs.vehicle(id) ?: return false
        if (!VinDecoder.valid(v.vin) || (!again && v.lookedUp == v.vin)) return false
        val vin = v.vin
        val found = runCatching { Lookup.fetch(vin) }.onFailure { Log.i("CVDrive", "VIN lookup: ${it.message}") }.getOrNull()
            ?: return false
        prefs.edit(id) {
            if (it.vin != vin) return@edit
            if ("make" !in it.typed) it.make = found.make
            if ("model" !in it.typed && found.model.isNotEmpty()) it.model = found.model
            if ("year" !in it.typed && found.year != null) it.year = found.year
            it.engine = found.engine
            it.fuel = found.fuel
            it.lookedUp = vin
        }
        return true
    }

    /** At start: vehicles whose VIN is known but not yet named, from before 0.8 or read offline. */
    fun catchUp(context: Context) {
        val prefs = context.drive.prefs
        for (v in prefs.vehicles) {
            if (!VinDecoder.valid(v.vin)) continue
            if (v.make.isEmpty() || (prefs.lookupOnline && v.lookedUp != v.vin)) identify(context, v.id)
        }
    }
}
