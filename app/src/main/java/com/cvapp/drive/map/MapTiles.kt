package com.cvapp.drive.map

import android.content.Context
import com.cvapp.drive.drive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.maplibre.android.MapLibre
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.offline.OfflineManager

/*
 * MapLibre gets the downloaded tiles from the app, never from the file. It carries a
 * SQLite of its own, and two SQLites in one process do not see each other's locks:
 * reading the file through mbtiles://, it cut the write-ahead log's index from under
 * a delete and the process died (SIGBUS); it could as well have spoiled the file.
 *
 * So the style asks https://tiles.cvdrive.invalid/{z}/{x}/{y}, and the HTTP client
 * MapLibre is given answers from MapStore before any connection is made. Whatever
 * else it might ask for is refused: the map never goes to the network.
 */
object MapTiles {
    const val HOST = "tiles.cvdrive.invalid"
    private val TILE = "application/x-protobuf".toMediaType()
    private var installed = false

    /** Before the first MapView; from the UI thread. */
    fun install(context: Context) {
        if (installed) return
        MapLibre.getInstance(context.applicationContext)
        val store = context.drive.maps
        HttpRequestUtil.setOkHttpClient(OkHttpClient.Builder()
            .addInterceptor { chain -> answer(chain.request(), store::tile) }.build())
        // Its log names every tile asked for, which is where the truck went.
        HttpRequestUtil.setLogEnabled(false)
        // The app answers with or without a network, so MapLibre is to ask either way.
        MapLibre.setConnected(true)
        // And keeps no second copy of what is on the phone already.
        OfflineManager.getInstance(context.applicationContext).setMaximumAmbientCacheSize(0, object : OfflineManager.FileSourceCallback {
            override fun onSuccess() {}
            override fun onError(message: String) {}
        })
        installed = true
    }

    /** 200 and the tile, 204 for a tile the phone has not, 403 for anything that is not a tile. */
    fun answer(request: Request, tile: (Int, Int, Int) -> ByteArray?): Response {
        val zxy = request.url.pathSegments.mapNotNull { it.toIntOrNull() }
        val isTile = request.url.host == HOST && zxy.size == 3 && request.url.pathSize == 3
        val data = if (isTile) tile(zxy[0], zxy[1], zxy[2]) else null
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(if (data != null) 200 else if (isTile) 204 else 403)
            .message(if (data != null) "OK" else if (isTile) "No such tile" else "Not from here")
            .body((data?.let(::plain) ?: ByteArray(0)).toResponseBody(TILE))
            .build()
    }

    /** Tiles are kept as they came, gzipped; MapLibre wants them open. */
    private fun plain(data: ByteArray): ByteArray =
        if (data.size > 2 && data[0] == 0x1f.toByte() && data[1] == 0x8b.toByte()) gunzip(data, 2) else data
}
