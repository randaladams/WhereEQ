package com.adamselite.whereeq

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.adamselite.whereeq.core.Area
import com.adamselite.whereeq.core.CharacterStatus
import com.adamselite.whereeq.core.Times

/** All characters at a glance, plus a search for an item on any of them. */
class MainActivity : Activity() {
    private lateinit var ui: Ui
    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private var query = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        val root = ui.column()
        val top = ui.row()
        top.addView(ui.label("WhereEQ", 24f, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(ui.button("Refresh") { reload() })
        root.addView(top)
        status = ui.label("", 13f, ui.dim)
        root.addView(status)
        root.addView(ui.search("Find an item on any character") { query = it.trim(); render() })
        list = ui.column()
        root.addView(list)
        setContentView(ui.page(root))
        Repo.snapshot?.let { render() }
    }

    override fun onResume() {
        super.onResume()
        reload() // Google Drive may have synced a newer copy while we were away.
    }

    private fun reload() {
        status.text = "Reading…"
        Repo.load(this) { render() }
    }

    private fun pickFiles() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(i, PICK)
    }

    @Deprecated("Platform API; fine for this small app")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK || resultCode != RESULT_OK || data == null) return
        val picked = ArrayList<Uri>()
        data.clipData?.let { c -> for (n in 0 until c.itemCount) picked.add(c.getItemAt(n).uri) }
        data.data?.let { picked.add(it) }
        if (picked.isEmpty()) return
        Repo.add(this, picked.distinct())
        reload()
    }

    private fun render() {
        val snap = Repo.snapshot ?: return
        list.removeAllViews()
        val ok = snap.sources.filter { it.pc != null }
        status.text = when {
            snap.sources.isEmpty() -> "No sync file picked yet."
            else -> "${snap.characters.size} characters · " + bankTotal(snap.characters) +
                ok.joinToString(", ") { val p = it.pc!!; "${p.pc} wrote ${Times.ago(p.written)}" }
                .ifEmpty { "couldn't read the sync file" }
        }
        if (snap.sources.any { it.stale }) list.addView(staleWarning())

        if (snap.sources.isEmpty()) {
            list.addView(ui.gap(16))
            list.addView(ui.label(
                "Pick the file WhereEQ shares through Google Drive: in the picker, open Google Drive, then the WhereEQ " +
                    "folder, and choose WhereEQ.json (it has every PC's characters merged).\n\n" +
                    "The app only reads the file. It never changes it.", 15f, ui.dim))
            list.addView(ui.gap(12))
            list.addView(ui.button("Pick sync file") { pickFiles() })
            return
        }

        if (query.length >= 2) renderSearch(snap.characters) else snap.characters.forEach { list.addView(characterCard(it, snap.sources.size > 1)) }

        list.addView(ui.heading("Sync files"))
        for (s in snap.sources) {
            val card = ui.card()
            card.addView(ui.label(s.name, 14f, bold = true))
            val pc = s.pc
            card.addView(
                if (pc != null) ui.label("From ${pc.pc}, written ${Times.ago(pc.written)} (${Times.stamp(pc.written)}) · ${pc.characters.size} characters", 13f, ui.dim)
                else ui.label(s.error ?: "Couldn't read it.", 13f, ui.color(R.color.warn))
            )
            if (s.stale) card.addView(ui.label(
                "Old copy: Google Drive says the file changed ${Times.ago(s.driveChanged?.let(::localTime))} " +
                    "(${Times.stamp(s.driveChanged?.let(::localTime))}).", 13f, ui.color(R.color.warn)))
            card.setOnLongClickListener { confirmRemove(s.uri, s.name); true }
            list.addView(card)
        }
        list.addView(ui.label("Long-press a file to remove it.", 12f, ui.dim))
        list.addView(ui.gap(8))
        list.addView(ui.button("Add another sync file") { pickFiles() })
    }

    private fun characterCard(c: CharacterStatus, manyPcs: Boolean): View {
        val card = ui.card()
        val r = ui.row()
        r.addView(ui.label(c.name, 18f, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
        r.addView(ui.label("${c.levelText} ${c.cls ?: ""}".trim(), 15f, ui.accent, bold = true))
        card.addView(r)

        val log = c.log
        val where = buildString {
            append(log?.zone ?: "Zone unknown")
            if (c.lastSeen != null) append(" · ${Times.ago(c.lastSeen)}")
            if (manyPcs && log != null) append(" on ${log.zoneFrom}")
        }
        card.addView(ui.label(where, 15f))

        val facts = listOfNotNull(
            log?.bindZone?.let { "Bind $it" },
            log?.guild?.let { "<$it>" },
            log?.bankPlat?.let { "${it.withCommas()} pp in bank" },
        )
        if (facts.isNotEmpty()) card.addView(ui.label(facts.joinToString(" · "), 13f, ui.dim))

        c.inventory?.let { i ->
            card.addView(ui.label("Bags ${i.bagSlotsFree} free of ${i.bagSlotsTotal} · Bank ${i.bankSlotsFree} free of ${i.bankSlotsTotal}", 13f, ui.dim))
        }
        card.setOnClickListener { startActivity(Intent(this, CharacterActivity::class.java).putExtra(CharacterActivity.NAME, c.name).putExtra(CharacterActivity.SERVER, c.server)) }
        return card
    }

    private fun renderSearch(chars: List<CharacterStatus>) {
        val q = query.lowercase()
        var found = 0
        for (c in chars) {
            val hits = c.inventory?.items.orEmpty().filter { q in it.name.lowercase() }
            if (hits.isEmpty()) continue
            found += hits.size
            val card = ui.card()
            card.addView(ui.label(c.name, 16f, bold = true))
            for (h in hits) {
                val place = when (h.area) { Area.Equipped -> "worn: ${h.where}"; else -> h.where }
                card.addView(ui.label("${h.name}${if (h.count > 1) " ×${h.count}" else ""} — $place", 14f))
            }
            c.inventoryTime?.let { card.addView(ui.label("Inventory from ${Times.ago(it)}", 12f, ui.dim)) }
            list.addView(card)
        }
        if (found == 0) list.addView(ui.label("No item matching \"$query\". Inventories are from each character's last /outputfile inventory.", 14f, ui.dim))
    }

    /** "23,456 pp banked · ": platinum from $P, all characters together (as WhereEQ's status bar). */
    private fun bankTotal(chars: List<CharacterStatus>): String {
        val banked = chars.mapNotNull { it.log?.bankPlat }
        return if (banked.isEmpty()) "" else "${banked.sum().withCommas()} pp banked · "
    }

    /** Google Drive handed over its old saved copy even after being asked for a fresh one. */
    private fun staleWarning(): View {
        val card = ui.card()
        card.addView(ui.label("Google Drive gave this app an old copy", 15f, ui.color(R.color.warn), bold = true))
        card.addView(ui.label(
            "Open the Google Drive app, go to the WhereEQ folder and pull down to refresh. If WhereEQ.json is marked " +
                "Available offline, turn that off. Then come back and tap Refresh.", 14f))
        return card
    }

    private fun localTime(ms: Long): java.time.LocalDateTime =
        java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(ms), java.time.ZoneId.systemDefault())

    private fun confirmRemove(uri: Uri, name: String) {
        AlertDialog.Builder(this)
            .setMessage("Stop reading $name? The file itself stays in Google Drive.")
            .setPositiveButton("Remove") { _, _ -> Repo.remove(this, uri); reload() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    companion object { private const val PICK = 1 }
}
