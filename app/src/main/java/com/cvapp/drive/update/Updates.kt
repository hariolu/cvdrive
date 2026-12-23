package com.cvapp.drive.update

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import com.cvapp.drive.BuildConfig
import com.cvapp.drive.R
import com.cvapp.drive.drive
import com.cvapp.drive.ui.Fmt
import com.cvapp.drive.ui.Host
import com.cvapp.drive.ui.Look
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

/**
 * The update as the driver sees it: found, offered, downloaded, handed to Android.
 *
 * The network is asked at most every six hours; a release already found is
 * written down and offered on every launch until it is installed.
 *
 * Installing replaces the running app, so nothing is offered or installed while a
 * trip is open: the recording would be cut in two.
 */
class Updates(private val host: Host) {
    private val activity: Activity get() = host.activity
    private val ui get() = host.ui
    private val prefs = host.activity.drive.prefs
    private val scope = MainScope()
    private var job: Job? = null
    private var sheet: Dialog? = null

    /** GitHub is being asked right now; Settings says so. */
    var checking = false
        private set
    private val onTheRoad: Boolean get() = activity.drive.recorder.active

    /** A launch by hand: a release already known is offered again without asking GitHub. */
    fun onLaunch() {
        val known = pending()
        if (known != null && !onTheRoad) offer(known) else check(force = false)
    }

    /** Back from Settings with "install unknown apps" allowed: the download it was for goes on. */
    fun onResume() {
        if (!prefs.updateWaitsForPermission) return
        // Back without it ends the attempt; the release is offered again on the next launch.
        prefs.updateWaitsForPermission = false
        if (Updater.canInstall(activity)) pending()?.let { install(it) }
    }

    fun onDestroy() {
        scope.cancel()
        sheet?.dismiss()
    }

    /** The release found earlier, if it is still newer than the installed app. */
    fun pending(): Release? {
        val release = prefs.pendingUpdate ?: return null
        if (Updater.isNewer(release)) return release
        prefs.pendingUpdate = null
        return null
    }

    fun check(force: Boolean) {
        if (job?.isActive == true) return
        if (!force && System.currentTimeMillis() - prefs.lastUpdateCheck < Updater.CHECK_INTERVAL_MS) return
        checking = true
        job = scope.launch {
            val release = Updater.fetchLatest()
            checking = false
            prefs.lastUpdateCheck = System.currentTimeMillis() // a failed check waits its turn too
            when {
                release == null -> if (force) host.toast("Couldn't reach GitHub to check for updates")
                Updater.isNewer(release) -> {
                    prefs.pendingUpdate = release
                    if (force || !onTheRoad) offer(release)
                }
                else -> {
                    prefs.pendingUpdate = null
                    if (force) host.toast("CVDrive ${BuildConfig.VERSION_NAME} is the latest version")
                }
            }
        }
    }

    private fun show(title: String, build: (LinearLayout) -> Unit): Dialog {
        sheet?.dismiss()
        return ui.sheet(activity, title, build).also { sheet = it }
    }

    private fun offer(release: Release) {
        show("CVDrive ${release.versionName} is available") { column ->
            column.addView(ui.text(13f, "muted", ui.regular, "You have ${BuildConfig.VERSION_NAME}." +
                if (release.sizeBytes > 0) " The update is ${Fmt.megabytes(release.sizeBytes)}." else ""), ui.gap(6))
            if (release.notes.isNotBlank()) column.addView(ui.text(15f, "text", ui.regular, Updater.unwrap(release.notes)), ui.gap(12))
            if (onTheRoad) column.addView(ui.text(13f, "muted", ui.regular,
                "A trip is being recorded. Update once it is closed, 10 minutes after the engine stops."), ui.gap(12))
            val buttons = mutableListOf(ui.sub("Later") { sheet?.dismiss() })
            if (!onTheRoad) buttons += ui.sub("Update", R.drawable.ic_mdi_download, on = true) { install(release) }
            column.addView(ui.grid(buttons, columns = 2, gap = 8), ui.gap(16))
        }
    }

    private fun install(release: Release) {
        if (onTheRoad) return offer(release)
        if (!Updater.canInstall(activity)) return askPermission()
        job?.cancel()
        lateinit var bar: ProgressBar
        lateinit var label: android.widget.TextView
        val dialog = show("Downloading CVDrive ${release.versionName}") { column ->
            bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progressTintList = ColorStateList.valueOf(Look.current.accent)
            }
            column.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(24)).apply { topMargin = ui.dp(12) })
            label = ui.text(14f, "muted", ui.medium, "0 %")
            column.addView(label, ui.gap(4))
            column.addView(ui.sub("Cancel") { sheet?.dismiss() }, ui.gap(14))
        }
        dialog.setCanceledOnTouchOutside(false)
        val download = scope.launch {
            val apk = Updater.download(activity.applicationContext, release) { pct ->
                activity.runOnUiThread {
                    bar.progress = pct
                    label.text = "$pct %"
                }
            }
            dialog.setOnDismissListener(null)
            dialog.dismiss()
            if (apk == null) host.toast("The download failed. Check the connection and try again.") else handOver(apk, release)
        }
        job = download
        dialog.setOnDismissListener { download.cancel() }
    }

    private fun askPermission() {
        show("Allow installing updates") { column ->
            column.addView(ui.text(15f, "text", ui.regular,
                "Android asks once before CVDrive may install its own updates. Turn on \"Allow from this source\": " +
                    "the download goes on by itself when you come back."), ui.gap(8))
            column.addView(ui.grid(listOf(
                ui.sub("Later") { sheet?.dismiss() },
                ui.sub("Open settings", on = true) {
                    prefs.updateWaitsForPermission = true
                    sheet?.dismiss()
                    runCatching { activity.startActivity(Updater.allowInstallIntent(activity)) }
                },
            ), columns = 2, gap = 8), ui.gap(16))
        }
    }

    private fun handOver(apk: File, release: Release) {
        // The engine may have started while the APK came down.
        if (onTheRoad) return offer(release)
        prefs.heldAtUpdate = activity.drive.recorder.state.value.dongle in HELD
        activity.drive.journal.note("update to ${release.versionName} handed to the installer")
        runCatching { activity.startActivity(Updater.installIntent(activity, apk)) }
            .onFailure { host.toast("This phone has no package installer") }
    }

    private companion object {
        /** The dongle's states to go on with after the update: the link up, or looked for. */
        val HELD = setOf("connected", "no-ecu", "looking")
    }
}
