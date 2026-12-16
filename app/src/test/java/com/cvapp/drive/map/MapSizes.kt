package com.cvapp.drive.map

import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/*
 * Not a test: writes assets/map/sizes.json, every state's map in bytes from the
 * latest build, for the list in Settings. Runs only when asked:
 *   CVDRIVE_MAP_SIZES=1 ./gradlew testDebugUnitTest --tests '*MapSizes*'
 */
class MapSizes {
    @Test
    fun countEveryState() {
        assumeTrue(System.getenv("CVDRIVE_MAP_SIZES") == "1")
        val states = UsState.parseAll(File("src/main/assets/map/states.json").readText())
        val only = System.getenv("CVDRIVE_MAP_ONLY")?.split(",")?.toSet()
        val build = Protomaps.latestBuild()
        val out = JSONObject().put("build", build)
        val sizes = JSONObject()
        for (s in states) {
            if (only != null && s.code !in only) continue
            val t0 = System.currentTimeMillis()
            val plan = MapDownload.plan(s, build)
            val tiles = plan.tiles.values.sumOf { it.size }
            println("${s.code} ${plan.bytes / 1048576} MB ${plan.pieces.size} contents $tiles tiles ${System.currentTimeMillis() - t0} ms")
            sizes.put(s.code, plan.bytes)
        }
        out.put("bytes", sizes)
        if (only == null) File("src/main/assets/map/sizes.json").writeText(out.toString(1) + "\n")
    }
}
