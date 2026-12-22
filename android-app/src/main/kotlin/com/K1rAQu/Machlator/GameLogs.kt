package com.K1rAQu.Machlator

import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File

/** The logs of a game's page: the last one (or the one picked), its tail, and what can be done with it. */
class GameLogs(private val activity: Activity, private val ui: UiKit, private val game: GameEntry) {
    companion object {
        const val REQ_EXPORT_LOG = 1003
    }

    /** The log that is shown and shared; a start sets its own. */
    var selected: File? = null
    private var meta: TextView? = null
    private var preview: TextView? = null
    private var gen = 0
    private fun dp(v: Int): Int = (v * activity.resources.displayMetrics.density).toInt()

    fun dir(): File = LogStorage.getLogsDir(activity)

    private fun all(): List<File> =
        dir().listFiles { f -> f.isFile && f.name.endsWith(".log") }?.toList().orEmpty().sortedByDescending { it.lastModified() }

    fun view(): View {
        val m = ui.body("", Ui.MUTED, 13f)
        val p = TextView(activity).apply {
            setTextColor(Ui.MUTED)
            textSize = 9.5f
            typeface = Ui.MONO
            background = RoundDrawable(Ui.BG_DEEP, Ui.LINE, dp(1).toFloat(), dp(16).toFloat())
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setTextIsSelectable(true)
        }
        meta = m
        preview = p
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(14))
            addView(TextView(activity).apply {
                text = str(R.string.run_log)
                setTextColor(Ui.TEXT)
                textSize = 15.5f
                typeface = Ui.MEDIUM
            })
            addView(m)
            addView(ui.row(
                ui.ghost(str(R.string.share), Ui.ACCENT) { share() },
                ui.ghost(str(R.string.to_downloads)) { export() },
            ))
            addView(ui.row(
                ui.ghost(str(R.string.all_logs)) { choose() },
                ui.ghost(str(R.string.copy_3)) { copyTail() },
                ui.ghost(str(R.string.refresh)) { load(latest = true) },
                gap = 6,
            ))
            // This game's logs and shader dumps (LogCleanup); every game's: the launcher's settings.
            addView(ui.ghost(str(R.string.delete_this_game_s_logs), Ui.MUTED) {
                val running = runCatching {
                    (activity.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).runningAppProcesses.orEmpty()
                        .any { it.processName.endsWith(":game") }
                }.getOrDefault(false)
                LogCleanup.confirmAndDelete(activity, game, running) {
                    selected = null
                    load(latest = true)
                }
            }, ui.full(View(activity), 6))
            addView(p, ui.full(View(activity), 10))
            load(latest = false)
        }
    }

    /** Shows the newest log ([latest]) or keeps the one picked. Nothing while the logs were never opened. */
    fun load(latest: Boolean) {
        val m = meta ?: return
        val p = preview ?: return
        val logs = all()
        if (latest || selected?.exists() != true) {
            val saved = LogStorage.gamePrefs(activity).getString(LogStorage.KEY_LAST_LOG, null)?.let { File(it) }?.takeIf { it.exists() }
            selected = logs.firstOrNull() ?: saved
        }
        val f = selected
        if (f == null || !f.exists()) {
            m.text = str(R.string.no_logs_yet, dir().absolutePath)
            p.text = str(R.string.the_tail_of_the_log_appears)
            return
        }
        // The file is read off the UI thread (a log is megabytes on shared storage: reading it here froze the screen
        // for seconds every time a game's screen opened); only its tail is kept.
        m.text = "${f.name} · ${sizeText(f.length())}\n${f.parent}"
        val mine = ++gen
        Thread {
            val tailCount = 150
            val tail = java.util.ArrayDeque<String>()
            var count = 0
            val err = runCatching {
                f.bufferedReader().useLines { seq ->
                    for (line in seq) {
                        count++
                        tail.addLast(line)
                        if (tail.size > tailCount) tail.removeFirst()
                    }
                }
            }.exceptionOrNull()
            activity.runOnUiThread {
                if (mine != gen || activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                m.text = "${f.name} · ${sizeText(f.length())} · " + plural(R.plurals.count_lines, count) + "\n${f.parent}"
                p.text = when {
                    err != null -> str(R.string.read_error, err.message)
                    count > tailCount -> str(R.string.last_of_lines, tailCount, count) + tail.joinToString("\n")
                    else -> tail.joinToString("\n")
                }
            }
        }.start()
    }

    private fun toast(text: String) = Toast.makeText(activity.applicationContext, text, Toast.LENGTH_SHORT).show()

    private fun current(): File? = selected?.takeIf { it.exists() }.also { if (it == null) toast(str(R.string.no_active_log)) }

    private fun share() {
        val f = current() ?: return
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, LogFileProvider.uriForLogFile(activity, f))
            putExtra(Intent.EXTRA_SUBJECT, "Machlator log ${f.name}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.startActivity(Intent.createChooser(send, str(R.string.send_log, f.name)))
    }

    private fun export() {
        val f = current() ?: return
        activity.startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, f.name)
        }, REQ_EXPORT_LOG)
    }

    /** The screen hands its picker results over; true when the request was ours. */
    fun onResult(requestCode: Int, uri: Uri): Boolean {
        if (requestCode != REQ_EXPORT_LOG) return false
        val src = selected?.takeIf { it.exists() } ?: return true
        // Off the UI thread (a debug log runs to hundreds of megabytes), and a copy that failed says so: up to 0.2.90 it
        // ran here, an error closed the launcher and a refused file still read "saved".
        val resolver = activity.applicationContext.contentResolver
        Thread {
            val ok = runCatching {
                resolver.openOutputStream(uri)?.use { out -> src.inputStream().use { it.copyTo(out) } } != null
            }.getOrDefault(false)
            activity.runOnUiThread { toast(if (ok) str(R.string.log_saved, src.name) else str(R.string.could_not_write_the_file)) }
        }.start()
        return true
    }

    private fun choose() {
        val logs = all()
        if (logs.isEmpty()) {
            toast(str(R.string.no_logs))
            return
        }
        AlertDialog.Builder(activity)
            .setTitle(str(R.string.choose_a_log_file))
            .setItems(logs.map { "${it.name} (${sizeText(it.length())})" }.toTypedArray()) { _, which ->
                selected = logs[which]
                load(latest = false)
            }
            .show()
    }

    private fun copyTail() {
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Machlator Log", preview?.text ?: ""))
        toast(str(R.string.log_tail_copied))
    }
}
