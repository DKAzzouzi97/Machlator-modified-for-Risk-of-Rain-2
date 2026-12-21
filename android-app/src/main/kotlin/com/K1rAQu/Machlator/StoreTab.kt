package com.K1rAQu.Machlator

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.view.KeyEvent
import android.widget.ProgressBar
import android.graphics.Bitmap
import android.graphics.Color
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.util.Locale

/**
 * EXPERIMENTAL (branch experimental/steam): the launcher's Store tab. One page for a store at a time (Steam, GOG):
 * signing in, the account's games that have a Mac build (kept on disk, with a search and a rescan), and installing
 * one. Everything happens on this page; the state itself lives in [SteamStore], so the page can be rebuilt at any
 * moment (a rotation, a return to the launcher) and shows the same thing.
 */
class StoreTab(
    private val activity: Activity,
    private val ui: UiKit,
    private val body: LinearLayout,
    /** Opens the system's folder picker and hands the chosen folder (as a path) to the callback. */
    private val pickFolder: (onPicked: (File) -> Unit) -> Unit,
    /** Opens the window of downloads (the floating button's). */
    private val openDownloads: () -> Unit,
) {
    private var store = 0  // 0 Steam, 1 GOG, 2 Epic

    private var query = ""

    /** The games of a store the list shows, and how many Mac games of the account it leaves out. */
    private class Picked<G>(val rows: List<Pair<G, StoreListing.State>>, val hidden: Int)

    /**
     * What the list shows ([StoreListing]): the short list (the default; user, 2026-12-10: what can run here) leaves
     * out the games known not to run, the long one ([SteamStore.showAll]) holds every Mac game, those that run first.
     * A game that could not be checked is in both. [state]: null for a game that is not one for the Mac.
     */
    private fun <G> pick(games: List<G>, name: (G) -> String, declaredArm: (G) -> Boolean, state: (G) -> StoreListing.State?): Picked<G> {
        val all = SteamStore.showAll(activity)
        val q = query.trim().lowercase()
        val found = games.filter { q.isEmpty() || name(it).lowercase().contains(q) }.mapNotNull { g -> state(g)?.let { g to it } }
        val rows = found.filter { (g, s) -> StoreListing.shown(s, all, declaredArm(g)) }
        val hidden = found.count { (g, s) -> s != StoreListing.State.CHECKING && !StoreListing.shown(s, all, declaredArm(g)) }
        return Picked(if (all) rows.sortedBy { (_, s) -> StoreListing.rank(s) } else rows, hidden)
    }

    /** What is said under a game's name of how it stands here, and its colour; null when nothing speaks against it. */
    private fun mark(state: StoreListing.State, shop: String, wrapper: String?, checking: Boolean): Pair<String, Int>? = when (state) {
        StoreListing.State.ARM, StoreListing.State.DECLARED -> null
        StoreListing.State.EON -> str(R.string.eon_a_windows_game_with_its) to Ui.WARN
        StoreListing.State.INTEL -> str(R.string.intel_only_needs_rosetta_will_not) to Ui.DANGER
        StoreListing.State.WRAPPER -> wrapperMark(wrapper ?: "Wine") to Ui.DANGER
        StoreListing.State.CONFLICT -> str(R.string.the_publisher_says_apple_silicon_the) to Ui.WARN
        StoreListing.State.UNREAD -> str(R.string.could_not_be_checked_did_not, shop) to Ui.WARN
        StoreListing.State.UNCLEAR -> str(R.string.which_processor_it_is_for_could) to Ui.WARN
        StoreListing.State.NOT_OWNED -> str(R.string.the_account_has_no_licence_for) to Ui.DANGER
        StoreListing.State.CASE_CLASH -> str(R.string.files_whose_names_differ_only_in) to Ui.DANGER
        StoreListing.State.NO_FILES -> str(R.string.gives_no_mac_files_of_this, shop) to Ui.DANGER
        StoreListing.State.NO_APP -> str(R.string.there_is_no_mac_app_app) to Ui.DANGER
        StoreListing.State.CHECKING -> (if (checking) str(R.string.being_checked)
            else str(R.string.not_checked_yet_installing_checks_it)) to Ui.DIM
    }

    /** What may stand in the way of the online play of a game that runs ([StoreListing.notes]); "" for nothing. */
    private fun onlineNote(notes: String): String {
        val names = notes.split(',').mapNotNull {
            when (it) {
                StoreListing.EOS -> "Epic Online Services"
                StoreListing.EAC -> "Easy Anti-Cheat"
                StoreListing.BATTLEYE -> "BattlEye"
                else -> null
            }
        }
        if (names.isEmpty()) return ""
        return str(R.string.uses_online_play_may_not_work, names.joinToString(", "))
    }

    /** A game's lines beside its state: the mark, and for a game that may run what its online services mean here. */
    private fun marksOf(state: StoreListing.State, shop: String, wrapper: String?, notes: String, checking: Boolean): List<Pair<String, Int>> =
        listOfNotNull(mark(state, shop, wrapper, checking),
            onlineNote(notes).takeIf { it.isNotEmpty() && !StoreListing.hopeless(state) }?.let { it to Ui.WARN })

    /** The line under a store's list: how many Mac games it leaves out, with the touch that shows them, and back. */
    private fun listFooter(host: LinearLayout, hidden: Int) {
        val all = SteamStore.showAll(activity)
        if (!all && hidden == 0) return
        host.addView(ui.ghost(if (all) str(R.string.show_only_games_that_run_here)
            else str(R.string.show) + plural(R.plurals.count_more_mac_games_not_running, hidden), Ui.MUTED) {
            SteamStore.setShowAll(activity, !all)
            renderRows(); renderGogRows(); renderEpicRows()
        }, full(14))
    }
    private var listHost: LinearLayout? = null
    private var preparing = ""  // the game (store and id) whose file lists are being read for the install dialog
    private var gogWeb: android.webkit.WebView? = null  // GOG's sign-in page, kept while the tab is redrawn
    private var epicWeb: android.webkit.WebView? = null  // Epic's sign-in page, the same way

    private fun dp(v: Int): Int = (v * activity.resources.displayMetrics.density).toInt()
    private fun gb(bytes: Long): String = String.format(Locale.US, "%.1f", bytes / (1024.0 * 1024 * 1024)) + str(R.string.gb)
    private fun mb(bytes: Long): String = String.format(Locale.US, "%.1f", bytes / (1024.0 * 1024)) + str(R.string.mb_2)
    private fun full(top: Int = 8) = ui.full(View(activity), top)

    /** Called when the tab is shown and whenever the screen comes back. */
    fun attach() {
        SteamStore.load(activity)
        GogStore.load(activity)
        EpicStore.load(activity)
        val redraw = { activity.runOnUiThread { if (!activity.isFinishing && !activity.isDestroyed) render() } }
        SteamStore.onChange = redraw
        val archRedraw = { activity.runOnUiThread { if (!activity.isFinishing && !activity.isDestroyed) { renderRows(); renderGogRows(); renderEpicRows(); renderCheckLine() } } }
        SteamStore.onArch = archRedraw
        GogStore.onArch = archRedraw
        GogStore.onChange = redraw
        EpicStore.onArch = archRedraw
        EpicStore.onChange = redraw
        render()
        // Which games run here is read from their files in the background, once a run of the app and after each
        // reading of the list (what was read is kept by file list, so this is quick when nothing changed).
        if (!checkStarted) {
            checkStarted = true
            if (SteamStore.outdated) SteamStore.refresh(activity)
            else if (SteamStore.updatedAt != 0L) SteamStore.checkProcessors(activity)
            if (GogStore.outdated) GogStore.refresh(activity)
            else if (GogStore.updatedAt != 0L) GogStore.checkProcessors(activity)
            if (EpicStore.updatedAt != 0L) EpicStore.checkProcessors(activity)
        }
    }

    fun detach() {
        SteamStore.onChange = null
        SteamStore.onArch = null
        GogStore.onChange = null
        GogStore.onArch = null
        EpicStore.onChange = null
        EpicStore.onArch = null
        // A preparation does not outlive its window: it is cancelled (its thread ends at the next step).
        prepCancel?.invoke()
    }

    /** The window is gone: the sign-in pages go with it (a WebView holds its Activity and a Chromium renderer). */
    fun destroy() {
        gogWeb?.let { w -> (w.parent as? android.view.ViewGroup)?.removeView(w); runCatching { w.destroy() } }
        gogWeb = null
        epicWeb?.let { w -> (w.parent as? android.view.ViewGroup)?.removeView(w); runCatching { w.destroy() } }
        epicWeb = null
    }

    fun render() {
        body.removeAllViews()
        body.addView(header())
        body.addView(ui.segmented(listOf("Steam", "GOG", "Epic"), store) { i -> store = i; render() }.first,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(if (ui.landscape) 8 else 14); bottomMargin = dp(12)
            })
        if (store == 1) { renderGog(); return }
        if (store == 2) { renderEpic(); return }
        SteamStore.error?.let { body.addView(errorCard(it, "Steam") { SteamStore.recentLog() }, ui.panelLp()) }
        when (SteamStore.auth) {
            SteamStore.Auth.SIGNED_IN -> renderLibrary()
            SteamStore.Auth.SIGNED_OUT -> renderSignIn()
            SteamStore.Auth.BUSY -> renderWait(SteamStore.busyText, null)
            SteamStore.Auth.WAIT_APP -> renderWait(str(R.string.approve_the_sign_in_in_the), str(R.string.steam_is_waiting))
            SteamStore.Auth.NEED_CODE -> renderCode()
            SteamStore.Auth.QR -> renderQr()
        }
    }

    /**
     * The top of the tab: the title with the account's name under it, and at the right the account's actions as
     * icons (read the list again, sign out). Signed out: a short description instead, and no icons.
     */
    private fun header(): View {
        val steam = store == 0
        val epic = store == 2
        val signedIn = when (store) { 0 -> SteamStore.auth == SteamStore.Auth.SIGNED_IN; 1 -> GogStore.auth == GogStore.Auth.SIGNED_IN; else -> EpicStore.auth == EpicStore.Auth.SIGNED_IN }
        val refreshing = when (store) { 0 -> SteamStore.refreshing; 1 -> GogStore.refreshing; else -> EpicStore.refreshing }
        val shop = when (store) { 0 -> "Steam"; 1 -> "GOG"; else -> "Epic Games" }
        val name = when (store) { 0 -> SteamStore.account; 1 -> GogStore.account; else -> EpicStore.account } ?: shop
        val sub = when {
            !signedIn -> str(R.string.your_games_that_have_a_mac)
            refreshing -> name + str(R.string.reading_the_list)
            else -> name
        }
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(ui.screenTitle(str(R.string.store), sub, compact = ui.landscape), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (signedIn) {
            val refresh = ui.iconButton(Icon.REFRESH, if (refreshing) Ui.DIM else Ui.TEXT) {
                when (store) { 0 -> SteamStore.refresh(activity); 1 -> GogStore.refresh(activity); else -> EpicStore.refresh(activity) }
            }.apply {
                contentDescription = str(R.string.read_the_list_again)
                isEnabled = !refreshing
                // While the list is being read the icon turns.
                if (refreshing) {
                    val spin = android.animation.ObjectAnimator.ofFloat(this, "rotation", 0f, 360f).apply {
                        duration = 1100
                        repeatCount = android.animation.ValueAnimator.INFINITE
                        interpolator = android.view.animation.LinearInterpolator()
                        start()
                    }
                    // The tab is rebuilt at every change of the store's state: the animation ends with its icon
                    // instead of ticking on a removed view until the collector finds it.
                    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                        override fun onViewAttachedToWindow(v: View) {}
                        override fun onViewDetachedFromWindow(v: View) { spin.cancel() }
                    })
                }
            }
            row.addView(refresh, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(8) })
            if (steam) row.addView(ui.iconButton(Icon.SETTINGS, Ui.TEXT) { steamSettings() }.apply {
                contentDescription = str(R.string.steam_settings)
            }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(8) })
            row.addView(ui.iconButton(Icon.LOGOUT, Ui.DANGER) {
                AlertDialog.Builder(activity)
                    .setTitle(str(R.string.sign_out_of, shop))
                    .setMessage(str(R.string.the_key_of_this_device_and))
                    .setPositiveButton(str(R.string.sign_out)) { _, _ ->
                        if (steam) SteamStore.signOut(activity) else {
                            if (epic) EpicStore.signOut(activity) else GogStore.signOut(activity)
                            // The store's page remembers who signed in: forgotten too, so that another account can sign in.
                            runCatching { android.webkit.CookieManager.getInstance().removeAllCookies(null) }
                        }
                    }
                    .setNegativeButton(str(R.string.cancel), null).show()
            }.apply { contentDescription = str(R.string.sign_out) }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(8) })
        }
        return row
    }

    private fun errorCard(text: String, shop: String, details: () -> String): View {
        val p = ui.panel()
        p.addView(ui.header("", str(R.string.that_did_not_work)))
        p.addView(ui.body(text, Ui.DANGER, 13f).apply { setTextIsSelectable(true) })
        p.addView(ui.ghost(str(R.string.details_2), Ui.MUTED) {
            AlertDialog.Builder(activity).setTitle(shop).setMessage(details().ifEmpty { "-" }).setPositiveButton("OK", null).show()
        }, full(10))
        return p
    }

    // ---------------------------------------------------------------- signing in

    private fun renderSignIn() {
        val p = ui.panel()
        p.addView(ui.header("", str(R.string.sign_in_to_steam)))
        p.addView(ui.label(str(R.string.account_name), top = 0))
        val name = ui.input(SteamStore.account ?: "", mono = false).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        p.addView(name)
        p.addView(ui.label(str(R.string.password)))
        val password = ui.input("", mono = false).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        p.addView(password)
        p.addView(ui.primary(str(R.string.sign_in_2)) {
            val n = name.text.toString().trim()
            val pass = password.text.toString()
            if (n.isNotEmpty() && pass.isNotEmpty()) SteamStore.signInWithPassword(activity, n, pass)
        }, full(14))
        p.addView(ui.body(str(R.string.the_password_goes_to_steam_over), Ui.DIM, 12f))
        p.addView(ui.ghost(str(R.string.with_a_qr_code_from_another), Ui.MUTED) {
            SteamStore.signInWithQr(activity)
        }, full(12))
        body.addView(p, ui.panelLp())
    }

    private fun renderWait(text: String, title: String?) {
        val p = ui.panel()
        p.addView(ui.header("", title ?: str(R.string.sign_in_to_steam)))
        p.addView(ui.body(text, Ui.TEXT, 14f))
        p.addView(ui.ghost(str(R.string.cancel), Ui.MUTED) { SteamStore.cancelSignIn() }, full(14))
        body.addView(p, ui.panelLp())
    }

    private fun renderCode() {
        val p = ui.panel()
        p.addView(ui.header("", if (SteamStore.codeWasWrong) str(R.string.that_code_did_not_fit_once) else str(R.string.steam_guard_code)))
        p.addView(ui.body(if (SteamStore.codeMailedTo.isEmpty()) str(R.string.the_code_the_steam_app_shows)
            else str(R.string.the_code_steam_mailed_to) + SteamStore.codeMailedTo))
        val field = ui.input("", mono = true).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        p.addView(field, full(10))
        p.addView(ui.row(
            ui.ghost(str(R.string.cancel), Ui.MUTED) { SteamStore.cancelSignIn() },
            ui.primary(str(R.string.continue_text)) { if (field.text.toString().isNotBlank()) SteamStore.submitCode(field.text.toString()) },
        ))
        body.addView(p, ui.panelLp())
    }

    private fun renderQr() {
        val p = ui.panel()
        p.addView(ui.header("", str(R.string.sign_in_with_a_qr_code)))
        // The address is not opened on this phone: the Steam app refuses a sign-in opened that way (tried, 0.1.34).
        p.addView(ui.body(str(R.string.scan_the_code_with_the_steam)))
        SteamStore.qrUrl?.let { QrCode.encode(it) }?.let { code ->
            val quiet = 4
            val side = code.size + 2 * quiet
            val bmp = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            for (y in code.indices) for (x in code.indices) if (code[y][x]) bmp.setPixel(x + quiet, y + quiet, Color.BLACK)
            val px = dp(210)
            p.addView(ImageView(activity).apply { setImageBitmap(Bitmap.createScaledBitmap(bmp, px, px, false)) },
                LinearLayout.LayoutParams(px, px).apply { topMargin = dp(14); gravity = Gravity.CENTER_HORIZONTAL })
        }
        p.addView(ui.ghost(str(R.string.back_to_the_name_and_password), Ui.MUTED) { SteamStore.cancelSignIn() }, full(14))
        body.addView(p, ui.panelLp())
    }

    // ---------------------------------------------------------------- the library of the store

    private fun renderLibrary() {
        if (SteamStore.updatedAt == 0L) {
            if (!SteamStore.refreshing && SteamStore.error == null) SteamStore.refresh(activity)
            val wait = ui.panel()
            wait.addView(ui.body(if (SteamStore.refreshing) str(R.string.reading_the_list_of_your_games)
                else str(R.string.the_list_has_not_been_read), Ui.TEXT, 14f))
            body.addView(wait, ui.panelLp())
            return
        }
        val list = ui.panel()
        val search = ui.input(query, mono = false).apply {
            hint = str(R.string.search_by_name)
            setHintTextColor(Ui.DIM)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val q = s?.toString() ?: ""
                    if (q != query) { query = q; renderRows() }
                }
            })
        }
        list.addView(search)
        checkHost = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        list.addView(checkHost)
        listHost = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        list.addView(listHost)
        body.addView(list, ui.panelLp())
        renderCheckLine()
        renderRows()
    }

    private var checkHost: LinearLayout? = null

    /**
     * The games are looked at in the background (each game's file list and the start of its executable) and join the
     * short list when they turn out to fit. While that look runs,
     * one quiet line says how far it is. Up to 0.2.94 this place held two lines of counts and three buttons (show all,
     * check now, stop): the player asked for the list alone (2026-12-10).
     */
    private fun renderCheckLine() {
        val host = checkHost ?: return
        host.removeAllViews()
        val running = when (store) { 0 -> SteamStore.archRunning; 1 -> GogStore.archRunning; else -> EpicStore.archRunning }
        if (!running) return
        val done = when (store) { 0 -> SteamStore.archDone; 1 -> GogStore.archDone; else -> EpicStore.archDone }
        val total = when (store) { 0 -> SteamStore.archTotal; 1 -> GogStore.archTotal; else -> EpicStore.archTotal }
        host.addView(ui.body(str(R.string.looking_for_games_that_run_here, done, total), Ui.DIM, 12f).apply { setPadding(0, dp(8), 0, 0) })
    }

    /** What an empty list says: the look is still running, nothing was found for the search, or there is nothing to show. */
    private fun emptyText(running: Boolean): String = when {
        query.isNotBlank() -> str(R.string.nothing_found_for, query)
        running -> str(R.string.no_game_found_yet)
        SteamStore.showAll(activity) -> str(R.string.the_account_has_no_games_for)
        else -> str(R.string.the_account_has_no_games_with)
    }

    /**
     * The library's installations as the store tabs see them, after giving the [store]'s earlier ones (from before
     * 0.2.17) their store id ([GameLibrary.migrateStoreAppIds]; [candidates]: the store's games, id and folder).
     */
    private fun installedRecs(store: String, candidates: List<Pair<String, String>>): List<StoreInstalls.Rec> = runCatching {
        GameLibrary.storeRecs(GameLibrary.migrateStoreAppIds(activity, store, candidates))
    }.getOrDefault(emptyList())

    private fun renderRows() {
        val host = listHost ?: return
        if (store != 0) return
        host.removeAllViews()
        val picked = pick(SteamStore.games, { it.name }, SteamStore::declaredArm, SteamStore::stateOf)
        val all = picked.rows
        if (all.isEmpty()) {
            host.addView(ui.body(emptyText(SteamStore.archRunning), Ui.MUTED, 13f).apply { setPadding(0, dp(14), 0, dp(4)) })
            listFooter(host, picked.hidden)
            return
        }
        val installDir = DmgInstallUi.defaultInstallDir(activity)
        val installed = installedRecs("steam", SteamStore.games.map { it.appId.toString() to StoreJob.folderFor(installDir, it.name, "Steam ${it.appId}").absolutePath })
        for ((g, state) in all.take(MAX_ROWS)) {
            // The line under the name: the size and the add-ons the account has for the game; then what speaks against
            // it. A game that will not run can be touched all the same: that reads its files anew and says what it is.
            val addOns = SteamStore.addOnsOf(g).size
            val sub = listOfNotNull(
                if (g.macBytes > 0) gb(g.macBytes) else null,
                if (addOns > 0) plural(R.plurals.count_add_ons, addOns) else null,
            ).joinToString(" · ")
            host.addView(ui.divider(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { topMargin = dp(10) })
            host.addView(row("steam", g.appId.toString(), g.name, sub, listOfNotNull(g.pictureUrl),
                StoreJob.folderFor(installDir, g.name, "Steam ${g.appId}"), installed,
                marks = marksOf(state, "Steam", SteamStore.wrapperOf(g), SteamStore.notesOf(g), SteamStore.archRunning), greyed = StoreListing.hopeless(state),
                manage = if (addOns > 0 || SteamStore.languagesOf(g).isNotEmpty()) ({ chooseParts(g, null) }) else null) { chooseParts(g, null) })
        }
        moreRows(host, all.size)
        listFooter(host, picked.hidden)
    }

    private fun moreRows(host: LinearLayout, count: Int) {
        if (count > MAX_ROWS) host.addView(ui.body(str(R.string.more_narrow_the_search_to_see, count - MAX_ROWS), Ui.DIM, 12f).apply { setPadding(0, dp(12), 0, 0) })
    }

    /**
     * A game of a store's list: its picture, name, a quiet line, what speaks against it ([marks], each with its
     * colour), and one icon for what can be done with it. [greyed]: it will not run; only the icon stays bright.
     */
    private fun row(shop: String, id: String, name: String, sub: String, pictures: List<String>, folder: File,
                    installed: List<StoreInstalls.Rec>, marks: List<Pair<String, Int>> = emptyList(), greyed: Boolean = false,
                    manage: (() -> Unit)? = null, manageIcon: Icon = Icon.COMPONENTS,
                    manageText: String = str(R.string.installed_add_ons_and_language),
                    install: () -> Unit): View {
        val texts = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(activity).apply {
            text = name
            setTextColor(if (greyed) Ui.MUTED else Ui.TEXT)
            textSize = 15f
            typeface = Ui.MEDIUM
        })
        if (sub.isNotEmpty()) texts.addView(ui.body(sub, if (greyed) Ui.DIM else Ui.MUTED, 12.5f).apply { setPadding(0, dp(2), 0, 0) })
        for ((text, color) in marks) texts.addView(ui.body(text, color, 12f).apply { setPadding(0, dp(2), 0, 0) })
        val key = "${shop}_$id"
        // Installed by this store only: the same game installed from another store is not this tab's (StoreInstalls).
        val here = StoreInstalls.isInstalled(installed, shop, id, folder.absolutePath)
        val mine = StoreJob.find(shop, id) != null
        // One icon, 44 dp to hit: install; in the downloads (opens their window); installed.
        val action: View = when {
            mine -> ui.iconButton(Icon.DOWNLOAD, Ui.ACCENT) { openDownloads() }.apply {
                background = RoundDrawable(Ui.ACCENT_SOFT, Ui.ACCENT, dp(1).toFloat(), dp(22).toFloat())
                contentDescription = str(R.string.in_downloads)
            }
            // Installed. Where the game has add-ons or language packs, the button opens their choice (what is missing
            // is downloaded); up to 0.2.94 that was a touch on the tick, which nobody took for a button.
            here && manage != null -> ui.iconButton(manageIcon, Ui.OK) { manage() }.apply {
                background = RoundDrawable(Ui.alpha(Ui.OK, 0x26), Ui.OK, dp(1).toFloat(), dp(22).toFloat())
                contentDescription = manageText
            }
            here -> ui.iconButton(Icon.CHECK, Ui.OK, filled = false) {}.apply {
                isClickable = false
                contentDescription = str(R.string.installed_5)
            }
            else -> ui.iconButton(Icon.DOWNLOAD, if (preparing == key) Ui.DIM else Ui.TEXT) { install() }.apply {
                // Also for a game that will not run: the touch reads its files anew and shows what was found (user,
                // 2026-12-15); nothing is downloaded before the player says so there.
                isEnabled = preparing.isEmpty()
                alpha = if (isEnabled || preparing == key) 1f else 0.4f
                contentDescription = str(R.string.install_2)
            }
        }
        return LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
            addView(StoreArt.view(activity, key, pictures, dp(ART_W), dp(ART_H), dp(8).toFloat()).apply { if (greyed) alpha = 0.45f },
                LinearLayout.LayoutParams(dp(ART_W), dp(ART_H)).apply { rightMargin = dp(12) })
            addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(action, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(10) })
        }
    }

    // ---------------------------------------------------------------- installing

    /** The reasons an installation cannot be prepared, in words for the player; what is not known is shown as it is. */
    private fun plain(why: String?): String = when {
        why == null -> "?"
        why.contains("no macOS depot") || why.contains("no files to download") && why.contains("no public manifest") ->
            str(R.string.the_store_has_no_files_of)
        why.contains("Steam did not answer about") -> str(R.string.steam_did_not_answer_in_time) + "\n\n$why"
        why.contains("not owned") -> str(R.string.the_account_has_no_licence_for_2)
        why.contains("GOG has no Mac build") || why.contains("no public Mac build") ->
            str(R.string.gog_has_no_mac_build_of)
        why.contains("Epic has no Mac build") -> str(R.string.epic_has_no_mac_build_of)
        why.contains("old JSON form") -> str(R.string.this_game_s_mac_build_is) + "\n\n$why"
        why.contains("two files differ only in case") -> str(R.string.the_game_has_files_whose_names) + "\n\n$why"
        else -> why
    }

    private fun folderUsable(parent: File): Boolean {
        val why = DmgInstallUi.folderProblem(parent) ?: return true
        AlertDialog.Builder(activity).setTitle(str(R.string.this_folder_cannot_be_used))
            .setMessage("${parent.absolutePath}: $why").setPositiveButton("OK", null).show()
        return false
    }

    // ---------------------------------------------------------------- the preparation window

    /** Cancels the preparation whose window is open (also when the tab goes away); null when none is. */
    private var prepCancel: (() -> Unit)? = null

    private fun stageText(p: StorePrep): String = when (p.stage) {
        StorePrep.Stage.CONNECT -> str(R.string.connecting_to_the_store)
        StorePrep.Stage.FILE_LISTS -> str(R.string.getting_the_list_of_files) +
            if (p.total > 1) str(R.string.of_parts, p.done, p.total) else ""
        StorePrep.Stage.PROCESSOR -> str(R.string.checking_whether_there_is_an_arm64)
        StorePrep.Stage.EXISTING -> if (p.total > 0) str(R.string.checking_already_downloaded_files_of_2, p.done, p.total) else str(R.string.checking_already_downloaded_files)
        StorePrep.Stage.ROOM -> str(R.string.calculating_the_space_needed)
    }

    /**
     * The window over the screen while a download is prepared: a spinner, the game, the stage in words with its
     * numbers, and Cancel. Nothing behind it can be touched; a touch outside does nothing; Back is Cancel. Cancel
     * stops the preparation at its next step (the journal keeps whatever was found of the files already there).
     */
    private fun prepWindow(name: String, prep: StorePrep, onCancel: () -> Unit): Dialog {
        val body = ui.panel()
        body.addView(ui.header("", name))
        val text = ui.body("", Ui.TEXT, 14f)
        val line = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(ProgressBar(activity).apply {
                isIndeterminate = true
                indeterminateTintList = ColorStateList.valueOf(Ui.ACCENT)
            }, LinearLayout.LayoutParams(dp(28), dp(28)))
            addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(14) })
        }
        body.addView(line, full(4))
        body.addView(ui.ghost(str(R.string.cancel), Ui.MUTED) { onCancel() }, full(16))
        val dialog = Dialog(activity).apply {
            requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
            setContentView(FrameLayout(activity).apply {
                setPadding(dp(16), dp(16), dp(16), dp(16))
                addView(body, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            })
            window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setLayout(minOf(activity.resources.displayMetrics.widthPixels, dp(480)), ViewGroup.LayoutParams.WRAP_CONTENT)
                setGravity(Gravity.CENTER)
            }
            setCancelable(false)
            setCanceledOnTouchOutside(false)
            setOnKeyListener { _, code, e ->
                if (code == KeyEvent.KEYCODE_BACK) { if (e.action == KeyEvent.ACTION_UP) onCancel(); true } else false
            }
        }
        val posted = java.util.concurrent.atomic.AtomicBoolean(false)
        fun update() { text.text = stageText(prep) }
        // The stages report from worker threads, the check of files once a file: one redraw waits at a time.
        prep.onChange = {
            if (posted.compareAndSet(false, true)) activity.runOnUiThread { posted.set(false); if (dialog.isShowing) update() }
        }
        update()
        dialog.show()
        return dialog
    }

    /**
     * Prepares a download behind the preparation window: [run] starts the store's preparation with the [StorePrep]
     * and a callback; the window closes when it ends (then [prepared] shows the install dialog or why there is none),
     * or at once on Cancel. A second preparation is not started while one runs.
     */
    private fun withPrepWindow(key: String, name: String, logTag: String, run: (StorePrep, (Boolean, String?, () -> Unit) -> Unit) -> Unit) {
        if (preparing.isNotEmpty()) return
        preparing = key
        renderRows(); renderGogRows(); renderEpicRows()
        val prep = StorePrep { StoreLog.i(logTag, it) }
        var dialog: Dialog? = null
        val cancel = {
            if (!prep.cancelled) {
                StoreLog.i(logTag, "prepare: $name: Cancel pressed")
                prep.cancel()
            }
            prepCancel = null
            dialog?.dismiss()
            preparing = ""
            if (!activity.isFinishing && !activity.isDestroyed) { renderRows(); renderGogRows(); renderEpicRows() }
        }
        prepCancel = cancel
        dialog = prepWindow(name, prep) { cancel() }
        run(prep) { ok, why, show ->
            activity.runOnUiThread {
                if (prep.cancelled) return@runOnUiThread
                prepCancel = null
                runCatching { dialog.dismiss() }
                prepared(ok, why, show)
            }
        }
    }

    /** What a store's "prepare" gives back, on the main thread: the install dialog, or why there is none. */
    private fun prepared(ok: Boolean, why: String?, show: () -> Unit) {
        activity.runOnUiThread {
            preparing = ""
            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
            renderRows()
            renderGogRows()
            renderEpicRows()
            if (!ok) AlertDialog.Builder(activity).setTitle(str(R.string.cannot_be_installed))
                .setMessage(plain(why)).setPositiveButton("OK", null).show()
            else show()
        }
    }

    /** Steam's names of languages for the phone's language; the game itself is English. */
    private fun systemLanguage(): String = when (Locale.getDefault().language) {
        "ru" -> "russian"; "uk" -> "ukrainian"; "de" -> "german"; "fr" -> "french"; "it" -> "italian"; "pl" -> "polish"; "ja" -> "japanese"
        "ko" -> "koreana"; "tr" -> "turkish"; "cs" -> "czech"; "hu" -> "hungarian"; "nl" -> "dutch"; "sv" -> "swedish"; "th" -> "thai"
        "es" -> if (Locale.getDefault().country in setOf("ES", "")) "spanish" else "latam"
        "pt" -> if (Locale.getDefault().country == "BR") "brazilian" else "portuguese"
        "zh" -> if (Locale.getDefault().country in setOf("TW", "HK")) "tchinese" else "schinese"
        else -> ""
    }

    /**
     * Before a game with add-ons or language packs is installed: which of them to take. The choice is kept for the
     * game; the same window, opened for an installed game, downloads what was added to it.
     */
    private fun chooseParts(game: SteamSession.Game, into: File?) {
        val addOns = SteamStore.addOnsOf(game)
        val languages = SteamStore.languagesOf(game)
        if (addOns.isEmpty() && languages.isEmpty()) { askInstall(game, into); return }
        val saved = activity.getSharedPreferences("machlator_steam", android.content.Context.MODE_PRIVATE).contains("choice_${game.appId}")
        val before = SteamStore.choiceFor(activity, game)
        val picked = HashSet<Int>(if (saved) before.addOns.map { it.appId } else addOns.filter { it.second > 0 }.map { it.first.appId })
        var language = if (saved) before.language else systemLanguage().takeIf { it in languages } ?: ""
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(6), dp(22), 0)
        }
        // Every add-on the account owns, by name, with its tick (user, 2026-12-10; up to 0.2.94 only add-ons with files
        // of their own had one, the rest were a line of names). One with files of its own is downloaded when ticked.
        // One without is part of the game's files and is unlocked by owning it: its tick is set and cannot be taken off.
        if (addOns.isNotEmpty()) {
            content.addView(ui.label(str(R.string.add_ons), top = 4))
            for ((a, bytes) in addOns.sortedBy { it.first.name.lowercase() }) {
                if (bytes > 0) {
                    content.addView(ui.check(a.name, gb(bytes), a.appId in picked) { on -> if (on) picked += a.appId else picked -= a.appId })
                } else {
                    content.addView(ui.check(a.name, str(R.string.in_the_game_s_own_files), true) {}.apply {
                        isEnabled = false
                        alpha = 0.6f
                    })
                }
            }
        }
        if (languages.isNotEmpty()) {
            content.addView(ui.label(str(R.string.language_pack)))
            val options = listOf(str(R.string.english_only)) + languages
            content.addView(ui.select(options, (languages.indexOf(language) + 1).coerceAtLeast(0)) { i -> language = if (i == 0) "" else languages[i - 1] }.first)
        }
        val changes = addOns.any { it.second > 0 } || languages.isNotEmpty()
        val b = AlertDialog.Builder(activity)
            .setTitle(game.name)
            .setView(android.widget.ScrollView(activity).apply { addView(content) })
        if (changes) {
            b.setNegativeButton(str(R.string.cancel), null)
            b.setPositiveButton(str(R.string.next)) { _, _ ->
                SteamStore.saveChoice(activity, game, SteamDownload.Choice(addOns.map { it.first }.filter { it.appId in picked }, language))
                askInstall(game, into)
            }
        } else {
            // Nothing to choose: for a game not installed yet the window is one step of the installation, for an
            // installed one it only shows what the game has.
            if (installedHere(game)) b.setPositiveButton(str(R.string.close), null)
            else {
                b.setNegativeButton(str(R.string.cancel), null)
                b.setPositiveButton(str(R.string.next)) { _, _ -> askInstall(game, into) }
            }
        }
        b.show()
    }

    private fun installedHere(game: SteamSession.Game): Boolean {
        val installDir = DmgInstallUi.defaultInstallDir(activity)
        val installed = installedRecs("steam", SteamStore.games.map { it.appId.toString() to StoreJob.folderFor(installDir, it.name, "Steam ${it.appId}").absolutePath })
        return StoreInstalls.isInstalled(installed, "steam", game.appId.toString(), StoreJob.folderFor(installDir, game.name, "Steam ${game.appId}").absolutePath)
    }

    /**
     * The add-ons and language window of an installed Steam game, asked for from the game's own page (the Steam tab
     * is shown under it). Says why when it cannot be shown.
     */
    fun openParts(appId: Int) {
        store = 0
        render()
        val game = SteamStore.games.firstOrNull { it.appId == appId }
        val why = when {
            SteamStore.auth != SteamStore.Auth.SIGNED_IN -> str(R.string.sign_in_to_steam_first)
            game == null -> str(R.string.steam_s_list_does_not_have)
            SteamStore.addOnsOf(game).isEmpty() && SteamStore.languagesOf(game).isEmpty() ->
                str(R.string.the_account_has_no_add_ons)
            else -> null
        }
        if (why != null) {
            android.widget.Toast.makeText(activity, why, android.widget.Toast.LENGTH_LONG).show()
            return
        }
        if (game != null) chooseParts(game, null)
    }

    /** Reads the game's file lists, looks at its executable, then asks before anything is downloaded. */
    private fun askInstall(game: SteamSession.Game, into: File?) {
        val parent = into ?: StoreJob.installedParent(activity, "steam", game.appId.toString()) ?: DmgInstallUi.defaultInstallDir(activity)
        if (preparing.isNotEmpty() || !folderUsable(parent)) return
        // The network first (its question, if any), then the preparation window: never two windows at once.
        StoreNet.gate(activity, game.name, go = {
            withPrepWindow("steam_${game.appId}", game.name, "MLR_STEAM") { prep, done ->
                SteamStore.prepare(activity, game, parent, prep) { p, why ->
                    done(p != null, why) {
                        confirmInstall(game.name, p!!.plan, p.exe, p.wrapper, p.room, p.free, p.remaining,
                            str(R.string.a_game_protected_by_steam_s),
                            start = { SteamStore.start(activity, p) }, another = { askInstall(game, it) })
                    }
                }
            }
        }, waitForWifi = {
            StoreJob.enqueueWaiting(activity, "steam", game.appId.toString(), game.name, StoreJob.destFor(activity, "steam", game.appId.toString(), parent, game.name, "Steam ${game.appId}"))
            renderRows()
        })
    }

    /** An installed GOG game: its files are compared with GOG's list, and only what differs is downloaded. */
    private fun repairGog(game: GogSession.Game) {
        AlertDialog.Builder(activity).setTitle(game.title)
            .setMessage(str(R.string.check_the_game_s_files_they))
            .setNegativeButton(str(R.string.cancel), null)
            .setPositiveButton(str(R.string.check)) { _, _ -> askInstallGog(game, null) }
            .show()
    }

    private fun askInstallGog(game: GogSession.Game, into: File?) {
        val parent = into ?: StoreJob.installedParent(activity, "gog", game.id) ?: DmgInstallUi.defaultInstallDir(activity)
        if (preparing.isNotEmpty() || !folderUsable(parent)) return
        StoreNet.gate(activity, game.title, go = {
            withPrepWindow("gog_${game.id}", game.title, "MLR_GOG") { prep, done ->
                GogStore.prepare(activity, game, parent, prep) { p, why ->
                    done(p != null, why) {
                        confirmInstall(game.title, p!!.plan, p.exe, p.wrapper, p.room, p.free, p.remaining, "",
                            start = { GogStore.start(activity, p) }, another = { askInstallGog(game, it) })
                    }
                }
            }
        }, waitForWifi = {
            StoreJob.enqueueWaiting(activity, "gog", game.id, game.title, StoreJob.destFor(activity, "gog", game.id, parent, game.title, "GOG ${game.id}"))
            renderGogRows()
        })
    }

    /** How a Windows game in a wrapper is marked in the lists. */
    private fun wrapperMark(kind: String): String =
        str(R.string.windows_game_in_a_wrapper_will, kind)

    private fun confirmInstall(title: String, plan: StoreDownload.Plan, exe: StoreDownload.Executable?, wrapper: WrapperCheck.Found?,
                               room: Long, free: Long, remaining: Long,
                               storeNote: String, start: () -> Unit, another: (File) -> Unit, notes: String = plan.notes) {
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(6), dp(22), 0)
        }
        fun line(text: String, color: Int = Ui.MUTED) = content.addView(TextView(activity).apply {
            this.text = text
            setTextColor(color)
            textSize = 13.5f
            setLineSpacing(0f, 1.15f)
            setPadding(0, dp(6), 0, 0)
        })
        // A wrapper with its own translator for arm64 (newer eON ports): nothing speaks against trying it.
        val tryWrapper = exe?.info?.hasArm64 == true && wrapper?.translatesForArm == true
        val arm = exe?.info?.hasArm64 == true && (wrapper == null || tryWrapper)
        when {
            tryWrapper -> line(str(R.string.a_windows_game_in_an_eon), Ui.WARN)
            // A second check beside the executable's: an arm64 executable may be the wrapper itself.
            wrapper != null -> line(str(R.string.a_windows_game_in_an_wrapper, wrapper.kind, wrapper.evidence.joinToString("; ")), Ui.DANGER)
            exe == null -> line(str(R.string.the_program_the_game_starts_with), Ui.WARN)
            !exe.info.isMachO -> line(str(R.string.what_the_game_starts_with_is, exe.path), Ui.WARN)
            // arm64 is what most listed games are: nothing to say (the player's remark: too much text here).
            arm -> {}
            // The file the answer was read from is named: the player may have read elsewhere that the game has an arm64
            // build (2026-12-15, Mafia III), and what counts is what this store gives.
            else -> line(str(R.string.checked_just_now_the_store_s, exe.path, exe.info.describe()), Ui.DANGER)
        }
        if (arm) onlineNote(notes).takeIf { it.isNotEmpty() }?.let { line(it, Ui.WARN) }
        line(str(R.string.size) + gb(plan.bytes) +
            (if (remaining < plan.bytes) str(R.string.already_downloaded) + gb(plan.bytes - remaining) else ""), Ui.TEXT)
        line(str(R.string.into) + plan.dest.absolutePath)
        val enough = remaining == 0L || free >= room
        line(str(R.string.room_needed) + gb(room) + str(R.string.free_2) + gb(free),
            if (enough) Ui.MUTED else Ui.DANGER)
        if (!enough) line(str(R.string.not_enough_room_free_more_or, gb(room - free)), Ui.DANGER)
        // What is left out (depots of other platforms' languages, add-ons not chosen) and the links made as copies are
        // the store log's matter: the window used to print them as a paragraph of depot numbers.
        if (plan.leftOut.isNotEmpty()) StoreLog.i("MLR_STORE", "install $title: left out: ${plan.leftOut.joinToString("; ")}")
        if (plan.links.isNotEmpty()) StoreLog.i("MLR_STORE", "install $title: ${plan.links.size} links made as copies (${mb(plan.linkBytes)})")
        if (plan.skippedLinks.isNotEmpty()) line(str(R.string.links_that_cannot_be_followed_and) + plan.skippedLinks.take(4).joinToString("; "), Ui.WARN)
        if (storeNote.isNotEmpty()) line(storeNote, Ui.DIM)
        val b = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(android.widget.ScrollView(activity).apply { addView(content) })
            .setNegativeButton(str(R.string.cancel), null)
            .setNeutralButton(str(R.string.another_folder)) { _, _ -> pickFolder { chosen -> another(chosen) } }
        if (enough) b.setPositiveButton(if (arm || (exe == null && wrapper == null)) str(R.string.download_2) else str(R.string.download_anyway)) { _, _ ->
            // The download's notification needs the player's leave on Android 13 and later; the download works without it.
            if (activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                runCatching { activity.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 0) }
            start()
        }
        b.show()
    }

    // ---------------------------------------------------------------- Steam's settings

    /**
     * The Steam settings window, in the style of the downloads window: for now the download region. A region is the
     * cell id asked for with the list of content servers. The regions and their names are Steam's own list (the one its
     * desktop client offers, read from app 7's description: [SteamRegions]); until it was read once, the regions Steam's
     * server lists named so far are shown by number.
     */
    private fun steamSettings() {
        val body = ui.panel()
        body.addView(ui.header("", str(R.string.steam_settings)))
        // Which games the list holds (user, 2026-12-15); the same choice as the line under the list.
        body.addView(ui.label(str(R.string.games_in_the_list), top = 0))
        body.addView(ui.select(listOf(str(R.string.only_arm64_what_runs_here),
            str(R.string.all_games_for_mac)), if (SteamStore.showAll(activity)) 1 else 0) { i ->
            SteamStore.setShowAll(activity, i == 1)
            renderRows(); renderGogRows(); renderEpicRows()
        }.first)
        body.addView(ui.body(str(R.string.with_all_games_shown_those_that), Ui.DIM, 12f))
        body.addView(ui.label(str(R.string.download_region), top = 18))
        val logon = SteamStore.logonRegion(activity)
        val named = SteamRegions.sortedIn(SteamStore.namedRegions(activity), L10n.language)
        val nameOf = named.associate { it.cell to it.nameIn(L10n.language) }
        fun label(cell: Int) = nameOf[cell] ?: str(R.string.region, cell)
        val chosen = SteamStore.region(activity)
        val options = ArrayList<String>()
        val cells = ArrayList<Int>()
        options += str(R.string.automatic) + if (logon != 0) " (${label(logon)})" else ""
        cells += 0
        if (named.isNotEmpty()) {
            for (r in named) {
                options += r.nameIn(L10n.language) + if (r.cell == logon) str(R.string.steam_s_choice) else ""
                cells += r.cell
            }
        } else {
            for (r in SteamStore.regions(activity)) {
                options += label(r.cell) + (if (r.cell == logon) str(R.string.steam_s_choice) else "")
                cells += r.cell
            }
        }
        // A region chosen earlier keeps showing as chosen, also when Steam's list no longer has it.
        if (chosen != 0 && chosen !in cells) { options += label(chosen); cells += chosen }
        body.addView(ui.select(options, cells.indexOf(chosen).coerceAtLeast(0)) { i -> SteamStore.setRegion(activity, cells[i]) }.first)
        body.addView(ui.body(str(R.string.steam_serves_files_from_servers_in), Ui.DIM, 12f))

        // The account's online status (user, 2026-12-08: here, not in the store's header): what friends see while Steam
        // for games (the host) is signed in; a change applies at once when it is.
        body.addView(ui.label(str(R.string.online_status), top = 18))
        val personas = SteamHost.PERSONAS
        val personaNow = personas.indexOfFirst { it.state == SteamHost.personaState(activity) }.coerceAtLeast(0)
        body.addView(ui.select(personas.map { it.label }, personaNow) { i ->
            SteamHost.setPersonaState(activity, personas[i].state)
        }.first)
        body.addView(ui.body(str(R.string.friends_see_it_while_steam_for), Ui.DIM, 12f))

        // Steam for games (Steamworks): Valve's client for Android, downloaded from Valve, and the host signed in with it.
        body.addView(ui.label(str(R.string.steam_for_games), top = 18))
        val runtimeLine = ui.body("", Ui.TEXT, 13f)
        val hostLine = ui.body("", Ui.MUTED, 12.5f)
        val actions = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        body.addView(runtimeLine)
        body.addView(hostLine)
        body.addView(actions)
        // The host signs in when the app starts (SteamHost.startWithApp), unless switched off here (user, 2026-12-10).
        body.addView(ui.toggle(str(R.string.sign_in_to_steam_when_the),
            str(R.string.with_the_steam_client_downloaded_a),
            SteamHost.autoSignIn(activity)) { on ->
            SteamHost.setAutoSignIn(activity, on)
            if (on) SteamHost.startWithApp(activity)
        }.first, full(10))
        body.addView(ui.body(str(R.string.games_that_use_steamworks_achievements_friends), Ui.DIM, 12f))
        fun fillSteamRuntime() {
            val installed = SteamRuntime.installedVersion(activity)
            val avail = SteamRuntime.available
            runtimeLine.text = when {
                SteamRuntime.busy != null -> SteamRuntime.busy + if (SteamRuntime.progress > 0f) " ${(SteamRuntime.progress * 100).toInt()}%" else ""
                installed != null -> str(R.string.steam_client_installed, installed) +
                    (if (avail != null && avail.version != installed) str(R.string.update_available_2, avail.version) else "")
                else -> str(R.string.steam_client_not_downloaded)
            } + (SteamRuntime.lastError?.let { "\n" + str(R.string.error) + it } ?: "")
            hostLine.text = str(R.string.steam_host) + SteamHost.describe(activity)
            actions.removeAllViews()
            if (SteamRuntime.busy != null) return
            if (!SteamHost.signedIn(activity)) {
                actions.addView(ui.body(str(R.string.sign_in_to_steam_first), Ui.MUTED, 12f))
                return
            }
            if (installed == null || (avail != null && avail.version != installed)) {
                actions.addView(ui.ghost(if (installed == null) str(R.string.download_the_steam_client_from_valve)
                    else str(R.string.update_the_steam_client), Ui.ACCENT) { SteamRuntime.download(activity) }, full(8))
            } else {
                actions.addView(ui.ghost(str(R.string.check_for_an_update), Ui.MUTED) { SteamRuntime.check(activity) }, full(8))
            }
            if (installed != null) {
                if (SteamHost.alive(activity)) actions.addView(ui.ghost(str(R.string.stop_the_steam_host), Ui.MUTED) { SteamHost.stop(activity) }, full(8))
                else actions.addView(ui.ghost(str(R.string.start_the_steam_host_sign_in), Ui.MUTED) {
                    SteamHost.start(activity, 0, null)?.let { android.widget.Toast.makeText(activity, it, android.widget.Toast.LENGTH_LONG).show() }
                }, full(8))
                actions.addView(ui.ghost(str(R.string.remove_the_steam_client), Ui.DANGER) { SteamRuntime.remove(activity) }, full(8))
            }
        }
        fillSteamRuntime()
        val ticker = android.os.Handler(android.os.Looper.getMainLooper())
        val tick = object : Runnable { override fun run() { fillSteamRuntime(); ticker.postDelayed(this, 1000) } }
        SteamRuntime.onChange = { activity.runOnUiThread { fillSteamRuntime() } }
        ticker.postDelayed(tick, 1000)
        if (SteamHost.signedIn(activity) && SteamRuntime.available == null && SteamRuntime.busy == null) SteamRuntime.check(activity)

        var dialog: Dialog? = null
        body.addView(ui.ghost(str(R.string.close), Ui.MUTED) { dialog?.dismiss() }, full(14))
        dialog = Dialog(activity).apply {
            requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
            setContentView(FrameLayout(activity).apply {
                setPadding(dp(16), dp(16), dp(16), dp(16))
                addView(android.widget.ScrollView(activity).apply { addView(body) },
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            })
            window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setLayout(minOf(activity.resources.displayMetrics.widthPixels, dp(480)), ViewGroup.LayoutParams.WRAP_CONTENT)
                setGravity(Gravity.CENTER)
            }
            setOnDismissListener { ticker.removeCallbacks(tick); SteamRuntime.onChange = null }
            show()
        }
    }

    // ---------------------------------------------------------------- GOG

    private var gogListHost: LinearLayout? = null

    private fun renderGog() {
        GogStore.error?.let { body.addView(errorCard(it, "GOG") { GogStore.recentLog() }, ui.panelLp()) }
        if (GogStore.auth != GogStore.Auth.WEB) gogWeb?.let { runCatching { it.destroy() }; gogWeb = null }
        when (GogStore.auth) {
            GogStore.Auth.SIGNED_OUT -> {
                val p = ui.panel()
                p.addView(ui.header("", str(R.string.sign_in_to_gog)))
                p.addView(ui.body(str(R.string.gog_s_own_sign_in_page)))
                p.addView(ui.primary(str(R.string.sign_in_2)) { GogStore.beginWeb() }, full(14))
                body.addView(p, ui.panelLp())
            }
            GogStore.Auth.WEB -> renderGogWeb()
            GogStore.Auth.BUSY -> {
                val p = ui.panel()
                p.addView(ui.header("", str(R.string.sign_in_to_gog)))
                p.addView(ui.body(str(R.string.finishing_the_sign_in), Ui.TEXT, 14f))
                body.addView(p, ui.panelLp())
            }
            GogStore.Auth.SIGNED_IN -> renderGogLibrary()
        }
    }

    /** GOG's sign-in page inside the tab. When it ends on GOG's "signed in" address, the code in it is taken. */
    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private fun renderGogWeb() {
        val p = ui.panel()
        p.addView(ui.header("", str(R.string.sign_in_to_gog)))
        val web = gogWeb ?: android.webkit.WebView(activity).apply {
            settings.javaScriptEnabled = true  // GOG's page does not work without it
            settings.domStorageEnabled = true
            fun seen(url: String?): Boolean {
                val code = GogSession.codeFrom(url ?: return false) ?: return false
                GogStore.finishSignIn(activity, code)
                return true
            }
            webViewClient = object : android.webkit.WebViewClient() {
                override fun shouldOverrideUrlLoading(view: android.webkit.WebView, request: android.webkit.WebResourceRequest): Boolean = seen(request.url.toString())
                override fun onPageStarted(view: android.webkit.WebView, url: String?, favicon: Bitmap?) { seen(url) }
            }
            // Inside the tab's own scrolling: a touch on the page scrolls the page.
            setOnTouchListener { v, _ -> v.parent?.requestDisallowInterceptTouchEvent(true); false }
            loadUrl(GogSession.AUTH_URL)
            gogWeb = this
        }
        (web.parent as? ViewGroup)?.removeView(web)
        p.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(if (ui.landscape) 300 else 540)))
        p.addView(ui.ghost(str(R.string.cancel), Ui.MUTED) { GogStore.cancelSignIn() }, full(12))
        body.addView(p, ui.panelLp())
    }

    private fun renderGogLibrary() {
        if (GogStore.updatedAt == 0L) {
            if (!GogStore.refreshing && GogStore.error == null) GogStore.refresh(activity)
            val wait = ui.panel()
            wait.addView(ui.body(if (GogStore.refreshing) str(R.string.reading_the_list_of_your_games_2)
                else str(R.string.the_list_has_not_been_read), Ui.TEXT, 14f))
            body.addView(wait, ui.panelLp())
            return
        }
        val list = ui.panel()
        list.addView(ui.input(query, mono = false).apply {
            hint = str(R.string.search_by_name)
            setHintTextColor(Ui.DIM)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val q = s?.toString() ?: ""
                    if (q != query) { query = q; renderGogRows() }
                }
            })
        })
        checkHost = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        list.addView(checkHost)
        gogListHost = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        list.addView(gogListHost)
        body.addView(list, ui.panelLp())
        renderCheckLine()
        renderGogRows()
    }

    private fun renderGogRows() {
        val host = gogListHost ?: return
        if (store != 1) return
        host.removeAllViews()
        val picked = pick(GogStore.games, { it.title }, { false }, GogStore::stateOf)
        val all = picked.rows
        if (all.isEmpty()) {
            host.addView(ui.body(emptyText(GogStore.archRunning), Ui.MUTED, 13f).apply { setPadding(0, dp(14), 0, dp(4)) })
            listFooter(host, picked.hidden)
            return
        }
        val installDir = DmgInstallUi.defaultInstallDir(activity)
        val installed = installedRecs("gog", GogStore.games.filter { GogStore.stateOf(it) != null }.map { it.id to StoreJob.folderFor(installDir, it.title, "GOG ${it.id}").absolutePath })
        for ((g, state) in all.take(MAX_ROWS)) {
            host.addView(ui.divider(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { topMargin = dp(10) })
            host.addView(row("gog", g.id, g.title, "", listOfNotNull(g.pictureUrl),
                StoreJob.folderFor(installDir, g.title, "GOG ${g.id}"), installed,
                marks = marksOf(state, "GOG", GogStore.wrapperOf(g), GogStore.notesOf(g), GogStore.archRunning), greyed = StoreListing.hopeless(state),
                manage = { repairGog(g) }, manageIcon = Icon.REFRESH,
                manageText = str(R.string.installed_check_and_repair_the_files)) { askInstallGog(g, null) })
        }
        moreRows(host, all.size)
        listFooter(host, picked.hidden)
    }

    // ---------------------------------------------------------------- Epic Games

    private var epicListHost: LinearLayout? = null

    private fun renderEpic() {
        EpicStore.error?.let { body.addView(errorCard(it, "Epic Games") { EpicStore.recentLog() }, ui.panelLp()) }
        if (EpicStore.auth != EpicStore.Auth.WEB) epicWeb?.let { runCatching { it.destroy() }; epicWeb = null }
        when (EpicStore.auth) {
            EpicStore.Auth.SIGNED_OUT -> {
                val p = ui.panel()
                p.addView(ui.header("", str(R.string.sign_in_to_epic_games)))
                p.addView(ui.body(str(R.string.epic_s_own_sign_in_page)))
                p.addView(ui.primary(str(R.string.sign_in_2)) { EpicStore.beginWeb() }, full(14))
                body.addView(p, ui.panelLp())
            }
            EpicStore.Auth.WEB -> renderEpicWeb()
            EpicStore.Auth.BUSY -> {
                val p = ui.panel()
                p.addView(ui.header("", str(R.string.sign_in_to_epic_games)))
                p.addView(ui.body(str(R.string.finishing_the_sign_in), Ui.TEXT, 14f))
                body.addView(p, ui.panelLp())
            }
            EpicStore.Auth.SIGNED_IN -> renderEpicLibrary()
        }
    }

    /**
     * Epic's sign-in page inside the tab. After the sign-in it goes to an address whose text is a small JSON object with
     * a one-time code: the text is read there (the code is in no address).
     */
    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private fun renderEpicWeb() {
        val p = ui.panel()
        p.addView(ui.header("", str(R.string.sign_in_to_epic_games)))
        val web = epicWeb ?: android.webkit.WebView(activity).apply {
            settings.javaScriptEnabled = true  // Epic's page does not work without it
            settings.domStorageEnabled = true
            var taken = false
            var empty = 0
            webViewClient = object : android.webkit.WebViewClient() {
                override fun onPageFinished(view: android.webkit.WebView, url: String?) {
                    if (taken || !EpicSession.isRedirect(url)) return
                    view.evaluateJavascript("document.body ? document.body.innerText : ''") { text ->
                        val code = EpicSession.codeFromPage(text ?: "")
                        if (code != null && !taken) {
                            taken = true
                            EpicStore.finishSignIn(activity, code)
                        } else if (code == null && ++empty <= 3) {
                            // Not signed in yet (the redirect without a session): back to the sign-in page.
                            StoreLog.i("MLR_EPIC", "sign-in: the redirect page holds no code yet; showing the sign-in page again")
                            view.loadUrl(EpicSession.AUTH_URL)
                        }
                    }
                }
            }
            setOnTouchListener { v, _ -> v.parent?.requestDisallowInterceptTouchEvent(true); false }
            loadUrl(EpicSession.AUTH_URL)
            epicWeb = this
        }
        (web.parent as? ViewGroup)?.removeView(web)
        p.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(if (ui.landscape) 300 else 540)))
        p.addView(ui.ghost(str(R.string.cancel), Ui.MUTED) { EpicStore.cancelSignIn() }, full(12))
        body.addView(p, ui.panelLp())
    }

    private fun renderEpicLibrary() {
        if (EpicStore.updatedAt == 0L) {
            if (!EpicStore.refreshing && EpicStore.error == null) EpicStore.refresh(activity)
            val wait = ui.panel()
            wait.addView(ui.body(if (EpicStore.refreshing) str(R.string.reading_the_list_of_your_games_3)
                else str(R.string.the_list_has_not_been_read), Ui.TEXT, 14f))
            body.addView(wait, ui.panelLp())
            return
        }
        val list = ui.panel()
        list.addView(ui.input(query, mono = false).apply {
            hint = str(R.string.search_by_name)
            setHintTextColor(Ui.DIM)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val q = s?.toString() ?: ""
                    if (q != query) { query = q; renderEpicRows() }
                }
            })
        })
        checkHost = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        list.addView(checkHost)
        epicListHost = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        list.addView(epicListHost)
        body.addView(list, ui.panelLp())
        renderCheckLine()
        renderEpicRows()
    }

    private fun renderEpicRows() {
        val host = epicListHost ?: return
        if (store != 2) return
        host.removeAllViews()
        val picked = pick(EpicStore.games, { it.title }, { false }, EpicStore::stateOf)
        val all = picked.rows
        if (all.isEmpty()) {
            host.addView(ui.body(emptyText(EpicStore.archRunning), Ui.MUTED, 13f).apply { setPadding(0, dp(14), 0, dp(4)) })
            listFooter(host, picked.hidden)
            return
        }
        val installDir = DmgInstallUi.defaultInstallDir(activity)
        val installed = installedRecs("epic", EpicStore.games.map { it.appName to StoreJob.folderFor(installDir, it.title, "Epic ${it.appName}").absolutePath })
        for ((g, state) in all.take(MAX_ROWS)) {
            host.addView(ui.divider(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { topMargin = dp(10) })
            host.addView(row("epic", g.appName, g.title, "", g.pictureUrls,
                StoreJob.folderFor(installDir, g.title, "Epic ${g.appName}"), installed,
                marks = marksOf(state, "Epic Games", EpicStore.wrapperOf(g), epicNotes(EpicStore.notesOf(g)), EpicStore.archRunning), greyed = StoreListing.hopeless(state)) { askInstallEpic(g, null) })
        }
        moreRows(host, all.size)
        listFooter(host, picked.hidden)
    }

    /** Games of Epic's store carry its library as a rule and are given their sign-in here: nothing to warn of. */
    private fun epicNotes(notes: String): String = notes.split(',').filter { it != StoreListing.EOS }.joinToString(",")

    private fun askInstallEpic(game: EpicSession.Game, into: File?) {
        val parent = into ?: StoreJob.installedParent(activity, "epic", game.appName) ?: DmgInstallUi.defaultInstallDir(activity)
        if (preparing.isNotEmpty() || !folderUsable(parent)) return
        StoreNet.gate(activity, game.title, go = {
            withPrepWindow("epic_${game.appName}", game.title, "MLR_EPIC") { prep, done ->
                EpicStore.prepare(activity, game, parent, prep) { p, why ->
                    done(p != null, why) {
                        confirmInstall(game.title, p!!.plan, p.exe, p.wrapper, p.room, p.free, p.remaining,
                            str(R.string.the_game_signs_in_to_epic),
                            start = { EpicStore.start(activity, p) }, another = { askInstallEpic(game, it) }, notes = epicNotes(p.plan.notes))
                    }
                }
            }
        }, waitForWifi = {
            StoreJob.enqueueWaiting(activity, "epic", game.appName, game.title, StoreJob.destFor(activity, "epic", game.appName, parent, game.title, "Epic ${game.appName}"))
            renderEpicRows()
        })
    }

    companion object {
        /** The background check of the games' processors was started in this run of the app. */
        private var checkStarted = false
        const val MAX_ROWS = 150
        // The stores' small pictures are 231x87.
        const val ART_W = 85
        const val ART_H = 32
    }
}
