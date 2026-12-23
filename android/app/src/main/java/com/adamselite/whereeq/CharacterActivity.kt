package com.adamselite.whereeq

import android.app.Activity
import android.os.Bundle
import android.widget.LinearLayout
import com.adamselite.whereeq.core.Area
import com.adamselite.whereeq.core.CharacterStatus
import com.adamselite.whereeq.core.Note
import com.adamselite.whereeq.core.Times

/** Everything about one character: status, inventory, spellbook and friends. */
class CharacterActivity : Activity() {
    private lateinit var ui: Ui
    private lateinit var body: LinearLayout
    private lateinit var items: LinearLayout
    private var itemQuery = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        body = ui.column()
        setContentView(ui.page(body))
        val snap = Repo.snapshot
        if (snap != null) show() else Repo.load(this) { show() } // the app was restarted on this screen
    }

    private fun find(): Pair<CharacterStatus, Map<String, Note>>? {
        val snap = Repo.snapshot ?: return null
        val name = intent.getStringExtra(NAME) ?: return null
        val server = intent.getStringExtra(SERVER).orEmpty()
        val c = snap.characters.firstOrNull { it.name.equals(name, true) && it.server.equals(server, true) }
            ?: snap.characters.firstOrNull { it.name.equals(name, true) } ?: return null
        return c to snap.notes
    }

    private fun show() {
        body.removeAllViews()
        val (c, notes) = find() ?: run { body.addView(ui.label("Character not found in the sync files.", 15f, ui.dim)); return }
        val log = c.log

        body.addView(ui.label(c.name, 26f, bold = true))
        body.addView(ui.label("${c.levelText} ${c.cls ?: ""}".trim() + (if (c.server.isNotEmpty()) " · ${c.server}" else ""), 16f, ui.accent, bold = true))

        body.addView(ui.heading("Status"))
        val st = ui.card()
        fun fact(label: String, value: String?, note: String = "") {
            if (value.isNullOrEmpty()) return
            val r = ui.row()
            r.addView(ui.label(label, 14f, ui.dim), LinearLayout.LayoutParams(ui.dp(92), -2))
            val v = ui.column()
            v.addView(ui.label(value, 15f))
            if (note.isNotEmpty()) v.addView(ui.label(note, 12f, ui.dim))
            r.addView(v, LinearLayout.LayoutParams(0, -2, 1f))
            st.addView(r)
            st.addView(ui.gap(6))
        }
        fact("Zone", log?.zone, listOfNotNull(c.lastSeen?.let { "last seen ${Times.ago(it)} (${Times.stamp(it)})" },
            log?.zoneFrom?.takeIf { c.pcs.size > 1 }?.let { "on $it" }).joinToString(" "))
        fact("Level", c.level?.toString(), when {
            log?.levelSeen != null -> "from /who, ${Times.stamp(log.levelSeen)}"
            c.level != null -> "at least this (highest spell in the book)"
            else -> ""
        })
        c.xpPercent?.let { p ->
            fact("Experience", "$p% into level ${c.level}", (if ((c.level ?: 0) >= 60) "60 is the top level · " else "${100 - p}% to go · ") +
                "typed \$xp ${Times.stamp(log?.xpSeen)}")
        }
        fact("Bank", log?.bankPlat?.let { "${it.withCommas()} platinum" }, log?.bankPlatSeen?.let { "typed \$P ${Times.stamp(it)}" } ?: "")
        fact("Bind", log?.bindZone, log?.let { (if (it.bindHow == "/charinfo") "from /char" else "bound in this zone") + (it.bindSeen?.let { t -> ", ${Times.stamp(t)}" } ?: "") } ?: "")
        fact("Guild", log?.let { if (it.guildSeen == null) null else it.guild ?: "(none)" }, log?.guildSeen?.let { "from /who, ${Times.stamp(it)}" } ?: "")
        c.inventory?.let { i ->
            fact("Bags", "${i.bagSlotsFree} free of ${i.bagSlotsTotal} slots")
            fact("Bank slots", "${i.bankSlotsFree} free of ${i.bankSlotsTotal}")
        }
        fact("Shared by", c.pcs.joinToString(", "))
        if (log == null) st.addView(ui.label("No log facts yet: WhereEQ needs this character's eqlog file (/log on in game).", 13f, ui.dim))
        body.addView(st)

        val inv = c.inventory
        body.addView(ui.heading("Inventory" + (c.inventoryTime?.let { " · ${Times.ago(it)}" } ?: "")))
        if (inv == null) {
            body.addView(ui.label("No inventory yet. In game, type /outputfile inventory.", 14f, ui.dim))
        } else {
            body.addView(ui.search("Filter items") { itemQuery = it.trim().lowercase(); renderItems(c) })
            items = ui.column()
            body.addView(items)
            renderItems(c)
        }

        val book = c.spellbook
        if (!book.isNullOrEmpty()) {
            body.addView(ui.heading("Spellbook · ${book.size} spells" + (c.spellbookTime?.let { " · ${Times.ago(it)}" } ?: "")))
            val card = ui.card()
            val shown = ui.label("Tap to show", 14f, ui.accent)
            card.addView(shown)
            card.setOnClickListener {
                card.removeAllViews()
                for ((lvl, spells) in book.groupBy { it.level }.toSortedMap(compareByDescending { it })) {
                    card.addView(ui.label("Level $lvl", 13f, ui.dim, bold = true))
                    card.addView(ui.label(spells.joinToString("\n") { it.name.replace('`', '\'') }, 14f))
                    card.addView(ui.gap(6))
                }
                card.setOnClickListener(null)
            }
            body.addView(card)
        }

        val friends = c.friendNames
        if (friends.isNotEmpty()) {
            body.addView(ui.heading("Friends · ${friends.size}"))
            val card = ui.card()
            val known = log?.friends.orEmpty().associateBy { it.name.lowercase() }
            for (f in friends.sortedBy { it.lowercase() }) {
                val k = known[f.lowercase()]
                card.addView(ui.label(f, 15f, bold = true))
                val info = listOfNotNull(
                    k?.let { kk -> kk.level?.let { lvl -> "$lvl ${kk.cls ?: ""}".trim() } }, k?.race, k?.guild?.let { "<$it>" }, k?.zone,
                    k?.lastOnline?.let { "online ${Times.ago(it)}" },
                ).joinToString(" · ")
                if (info.isNotEmpty()) card.addView(ui.label(info, 13f, ui.dim))
                notes[f.lowercase()]?.let { card.addView(ui.label("Note: ${it.text}", 13f, ui.accent)) }
                card.addView(ui.gap(6))
            }
            body.addView(card)
        }
    }

    private fun renderItems(c: CharacterStatus) {
        val inv = c.inventory ?: return
        items.removeAllViews()
        val list = inv.items.filter { itemQuery.isEmpty() || itemQuery in it.name.lowercase() }
        if (list.isEmpty()) { items.addView(ui.label("Nothing matches.", 14f, ui.dim)); return }
        for (area in listOf(Area.Equipped, Area.Inventory, Area.Bank, Area.Cursor)) {
            val inArea = list.filter { it.area == area }
            if (inArea.isEmpty()) continue
            val card = ui.card()
            card.addView(ui.label(when (area) { Area.Equipped -> "Worn"; Area.Inventory -> "Bags"; Area.Bank -> "Bank"; Area.Cursor -> "Cursor" }, 14f, ui.accent, bold = true))
            for (item in inArea) {
                val r = ui.row()
                val left = ui.column()
                left.addView(ui.label(item.name + if (item.count > 1) " ×${item.count}" else "", 15f, bold = item.isBag))
                val sub = if (item.isBag) "${item.where} · ${item.bagFree} free of ${item.bagSlots}" else item.where
                left.addView(ui.label(sub, 12f, ui.dim))
                r.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
                card.addView(r)
                card.addView(ui.gap(4))
            }
            items.addView(card)
        }
    }

    companion object {
        const val NAME = "name"
        const val SERVER = "server"
    }
}
