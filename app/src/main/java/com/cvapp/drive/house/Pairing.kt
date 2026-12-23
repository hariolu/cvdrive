package com.cvapp.drive.house

import android.content.Context
import android.net.Uri
import android.os.Build
import com.cvapp.drive.LauncherIcon
import com.cvapp.drive.drive
import java.net.Inet4Address
import java.net.URI

/*
 * Pairing with the house: a code made in CV Panel → Car Trips → Vehicles → Phones is
 * traded once for a key that can only hand trips over. The code is typed in Settings,
 * or arrives with the house's address in a link: cvdrive://pair?house=<url>&code=<code>.
 *
 * Any web page can open such a link, so a link is never followed silently: the app asks
 * first, showing the address, and takes only an address on the home network. Trips go
 * to the house, never through the internet.
 */
object Pairing {
    data class Link(val house: String, val code: String)

    /** The link's address and code, or null if it is not a pairing link. */
    fun parse(uri: Uri?): Link? {
        if (uri == null || uri.scheme != "cvdrive" || uri.host != "pair") return null
        val house = uri.getQueryParameter("house")?.trim()?.trimEnd('/') ?: return null
        val code = uri.getQueryParameter("code")?.filter { it.isDigit() } ?: return null
        if (code.length !in 4..12) return null
        return Link(house, code)
    }

    /** True for an address on the home network: a private IPv4, a .local name, or a bare name. */
    fun onHomeNetwork(address: String): Boolean {
        val host = try {
            val u = URI(address)
            if (u.scheme != "http" && u.scheme != "https") return false
            u.host ?: return false
        } catch (_: Exception) {
            return false
        }
        if (host.endsWith(".local") || !host.contains('.')) return true
        val parts = host.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4 || parts.any { it !in 0..255 }) return false
        val ip = Inet4Address.getByAddress(parts.map { it.toByte() }.toByteArray())
        return ip.isSiteLocalAddress || ip.isLinkLocalAddress
    }

    /** Trades the code for the key and keeps both the address and the key. Blocking.
     *  Returns the house's name. */
    fun claim(context: Context, address: String, code: String): String {
        val url = address.trim().trimEnd('/')
        require(url.startsWith("http://") || url.startsWith("https://")) { "Type the house address and the code" }
        require(code.isNotEmpty()) { "Type the house address and the code" }
        val reply = House(url).claim(code, "${Build.MANUFACTURER} ${Build.MODEL}")
        val prefs = context.drive.prefs
        prefs.houseUrl = url
        prefs.houseKey = reply.getString("key")
        prefs.houseName = reply.optString("house")
        LauncherIcon.refresh(context)
        SyncJob.schedule(context)
        return prefs.houseName.ifEmpty { url }
    }
}
