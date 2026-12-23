package com.zinccast.app.ui

import android.util.Log
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zinccast.app.core.Backup
import com.zinccast.app.core.Edition
import com.zinccast.app.core.ZincPrefs
import com.zinccast.app.zinc
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.time.LocalDate

/**
 * Settings › Save a backup and Restore a backup. The system's file screen picks the place, so the app
 * needs no permission and sees no other file. Create it with the activity (it registers for results).
 */
class BackupFlow(private val activity: AppCompatActivity, private val say: (String) -> Unit) {
    private val backup by lazy { Backup(activity.zinc) }

    private val createFile = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) run("save") {
            withContext(Dispatchers.IO) {
                backup.save(activity.contentResolver.openOutputStream(uri, "wt") ?: throw FileNotFoundException())
            }
            say("Backup saved")
        }
    }
    private val openFile = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) run("restore") {
            val input = withContext(Dispatchers.IO) { activity.contentResolver.openInputStream(uri) } ?: throw FileNotFoundException()
            done(input.use { backup.restore(it) })
        }
    }

    fun save() {
        MaterialAlertDialogBuilder(activity)
            .setTitle("Save a backup?")
            .setMessage("The file holds your playlists and favourites, shortcuts, recent casts, playback positions and settings.\n\n" +
                "Playlist links can contain your user name and password, so keep the file somewhere private.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Choose where") { _, _ -> launch { createFile.launch("${Edition.NAME} backup ${LocalDate.now()}.zip") } }
            .show()
    }

    fun restore() {
        MaterialAlertDialogBuilder(activity)
            .setTitle("Restore a backup?")
            .setMessage("What the file holds is added to what is here; nothing is deleted. Your settings change to those in the file.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Choose the file") { _, _ -> launch { openFile.launch(arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed")) } }
            .show()
    }

    /** Some phones have no file screen. */
    private fun launch(start: () -> Unit) {
        try { start() } catch (e: android.content.ActivityNotFoundException) { say("This phone has no app to choose files with.") }
    }

    private fun run(what: String, work: suspend () -> Unit) {
        activity.lifecycleScope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Backup.NotABackup) {
                say(e.message!!)
            } catch (e: Exception) {
                Log.w("ZincBackup", "$what failed: ${e.javaClass.simpleName}")
                say(if (what == "save") "Couldn't save the backup. Try another place." else if (e is IOException) "Couldn't read this file." else "Couldn't restore this backup.")
            }
        }
    }

    private fun done(r: Backup.Restored) {
        MaterialAlertDialogBuilder(activity)
            .setTitle("Backup restored")
            .setMessage(summary(r))
            .setPositiveButton("Done", null)
            // Every screen starts afresh with the restored settings.
            .setOnDismissListener {
                androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(ZincPrefs.nightModeFor(activity.zinc.prefs.appearance))
                activity.recreate()
            }
            .show()
    }

    companion object {
        fun summary(r: Backup.Restored): String {
            fun n(count: Int, one: String, many: String) = if (count == 0) null else if (count == 1) "1 $one" else "%,d $many".format(count)
            val added = listOfNotNull(n(r.playlists, "playlist", "playlists"), n(r.favourites, "favourite channel", "favourite channels"),
                n(r.shortcuts, "shortcut", "shortcuts"), n(r.positions, "playback position", "playback positions"))
            return (if (added.isEmpty()) "Everything in the file was here already." else "Added: ${added.joinToString(", ")}.") +
                (if (r.left.isEmpty()) "" else "\n\nNot added, because there is room for 20 playlists or their part of the file is damaged: ${r.left.joinToString(", ")}.")
        }
    }
}
