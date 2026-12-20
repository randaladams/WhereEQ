package com.adamselite.whereeq.core

import java.time.Duration
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// The shared-folder file WhereEQ writes on each PC: WhereEQ-<PC>-<id>.json (see WhereEQ's Services/SharedFolder.cs).
// This app only reads it. Times without a zone (from the game's log) are taken as this phone's local time.

data class Friend(
    val name: String, val lastOnline: LocalDateTime?, val level: Int?, val cls: String?,
    val race: String?, val guild: String?, val zone: String?,
)

data class LogFacts(
    val server: String,
    val level: Int?, val levelSeen: LocalDateTime?,
    val xpPercent: Int?, val xpLevel: Int?, val xpSeen: LocalDateTime?,
    val bankPlat: Long?, val bankPlatSeen: LocalDateTime?,
    val cls: String?,
    val zone: String?, val lastLine: LocalDateTime?,
    val guild: String?, val guildSeen: LocalDateTime?,
    val bindZone: String?, val bindSeen: LocalDateTime?, val bindHow: String?,
    val friends: List<Friend>,
    /** Which PC's file the zone and last-seen time came from. */
    val zoneFrom: String,
)

data class Spell(val level: Int, val name: String)

data class Note(val name: String, val text: String, val time: LocalDateTime?)

data class SharedChar(
    val name: String,
    val log: LogFacts?,
    val inventory: List<String>?, val inventoryTime: LocalDateTime?,
    val spellbook: List<Spell>?, val spellbookTime: LocalDateTime?,
    val iniFriends: List<String>?, val iniTime: LocalDateTime?,
)

data class SharedPc(
    val format: Int, val pc: String, val id: String, val written: LocalDateTime?,
    val notes: List<Note>, val characters: List<SharedChar>,
)

enum class Area { Equipped, Inventory, Bank, Cursor }

data class Item(
    val name: String, val count: Int, val area: Area, val where: String,
    val isBag: Boolean, val bagSlots: Int, val bagFree: Int,
)

data class Inventory(
    val items: List<Item>,
    val bagSlotsTotal: Int, val bagSlotsFree: Int,
    val bankSlotsTotal: Int, val bankSlotsFree: Int,
)

/** One character with everything every PC's file knows about them, newest first. */
data class CharacterStatus(
    val name: String,
    val log: LogFacts?,
    val inventory: Inventory?, val inventoryTime: LocalDateTime?, val inventoryFrom: String?,
    val spellbook: List<Spell>?, val spellbookTime: LocalDateTime?,
    val iniFriends: List<String>?,
    val pcs: List<String>,
) {
    val server: String get() = log?.server ?: ""

    /** Level from the log, else the highest spell in the book (at least that level). */
    val level: Int? get() = log?.level ?: spellbook?.maxOfOrNull { it.level }

    /** "$xp78" typed in game, if it's still for the current level. */
    val xpPercent: Int?
        get() = log?.xpPercent?.takeIf { log.xpLevel == null || log.xpLevel == level }

    val levelText: String
        get() = level?.let { l -> xpPercent?.let { "$l ($it%)" } ?: "$l" } ?: "?"

    val cls: String? get() = log?.cls

    val lastSeen: LocalDateTime? get() = log?.lastLine

    /** Most recent thing any file says about this character. */
    val lastActivity: LocalDateTime?
        get() = listOfNotNull(log?.lastLine, inventoryTime, spellbookTime).maxOrNull()

    val friendNames: List<String>
        get() = iniFriends ?: log?.friends?.map { it.name } ?: emptyList()
}

object Times {
    fun parse(s: String?): LocalDateTime? {
        if (s.isNullOrBlank()) return null
        return try {
            OffsetDateTime.parse(s).atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime()
        } catch (e: Exception) {
            try { LocalDateTime.parse(s) } catch (e: Exception) { null }
        }
    }

    /** Same wording as WhereEQ: "just now", "5m ago", "3h ago", "2d ago", or the date. */
    fun ago(t: LocalDateTime?, now: LocalDateTime = LocalDateTime.now()): String {
        if (t == null) return ""
        val d = Duration.between(t, now)
        return when {
            d.toMinutes() < 1 -> "just now"
            d.toHours() < 1 -> "${d.toMinutes()}m ago"
            d.toDays() < 1 -> "${d.toHours()}h ago"
            d.toDays() < 60 -> "${d.toDays()}d ago"
            else -> t.toLocalDate().toString()
        }
    }

    private val stamp = DateTimeFormatter.ofPattern("MMM d, h:mm a", Locale.US)
    fun stamp(t: LocalDateTime?): String = t?.format(stamp) ?: ""
}

object SyncFile {
    /** Reads one WhereEQ-<PC>-<id>.json. Throws IllegalArgumentException if it isn't one. */
    fun parse(text: String): SharedPc {
        val root = Json.parse(text).obj() ?: throw IllegalArgumentException("Not a WhereEQ file")
        val chars = root["Characters"].list() ?: throw IllegalArgumentException("Not a WhereEQ sync file (no Characters)")
        val pc = root.str("Pc") ?: ""
        return SharedPc(
            format = root.int("Format") ?: 1,
            pc = pc,
            id = root.str("Id") ?: "",
            written = Times.parse(root.str("Written")),
            notes = root["Notes"].list().orEmpty().mapNotNull { it.obj() }.mapNotNull { n ->
                val name = n.str("Name") ?: return@mapNotNull null
                Note(name, n.str("Text") ?: "", Times.parse(n.str("Time")))
            },
            characters = chars.mapNotNull { it.obj() }.mapNotNull { c -> character(c, pc) },
        )
    }

    private fun character(c: Map<String, Any?>, pc: String): SharedChar? {
        val name = c.str("Name")?.takeIf { it.isNotBlank() } ?: return null
        return SharedChar(
            name = name,
            log = c["Log"].obj()?.let { log(it, pc) },
            inventory = c["Inventory"].list()?.mapNotNull { it as? String },
            inventoryTime = Times.parse(c.str("InventoryTime")),
            spellbook = c["Spellbook"].list()?.mapNotNull { it.obj() }?.mapNotNull { s ->
                val n = s.str("Name") ?: return@mapNotNull null
                Spell(s.int("Level") ?: 0, n)
            },
            spellbookTime = Times.parse(c.str("SpellbookTime")),
            iniFriends = c["IniFriends"].list()?.mapNotNull { it as? String },
            iniTime = Times.parse(c.str("IniTime")),
        )
    }

    private fun log(l: Map<String, Any?>, pc: String) = LogFacts(
        server = l.str("Server") ?: "",
        level = l.int("Level"), levelSeen = Times.parse(l.str("LevelSeen")),
        xpPercent = l.int("XpPercent"), xpLevel = l.int("XpLevel"), xpSeen = Times.parse(l.str("XpSeen")),
        bankPlat = l.long("BankPlat"), bankPlatSeen = Times.parse(l.str("BankPlatSeen")),
        cls = l.str("Class"),
        zone = l.str("Zone"), lastLine = Times.parse(l.str("LastLine")),
        guild = l.str("Guild"), guildSeen = Times.parse(l.str("GuildSeen")),
        bindZone = l.str("BindZone"), bindSeen = Times.parse(l.str("BindSeen")), bindHow = l.str("BindHow"),
        friends = l["Friends"].list().orEmpty().mapNotNull { it.obj() }.mapNotNull { f ->
            val n = f.str("Name") ?: return@mapNotNull null
            Friend(n, Times.parse(f.str("LastOnline")), f.int("Level"), f.str("Class"), f.str("Race"),
                f.str("Guild"), f.str("Zone"))
        },
        zoneFrom = pc,
    )
}

object Merge {
    private fun newer(theirs: LocalDateTime?, ours: LocalDateTime?) = theirs != null && (ours == null || theirs > ours)

    /** Each fact from whichever PC saw it last (as WhereEQ's LogState.MergedWith does). */
    fun logs(a: LogFacts, b: LogFacts): LogFacts {
        var m = a
        if (newer(b.lastLine, a.lastLine)) m = m.copy(lastLine = b.lastLine, zone = b.zone ?: m.zone, zoneFrom = b.zoneFrom)
        if (newer(b.levelSeen, a.levelSeen)) m = m.copy(level = b.level, levelSeen = b.levelSeen)
        if (newer(b.xpSeen, a.xpSeen)) m = m.copy(xpPercent = b.xpPercent, xpLevel = b.xpLevel, xpSeen = b.xpSeen)
        if (newer(b.bankPlatSeen, a.bankPlatSeen)) m = m.copy(bankPlat = b.bankPlat, bankPlatSeen = b.bankPlatSeen)
        if (newer(b.guildSeen, a.guildSeen)) m = m.copy(guild = b.guild, guildSeen = b.guildSeen)
        if (newer(b.bindSeen, a.bindSeen)) m = m.copy(bindZone = b.bindZone, bindSeen = b.bindSeen, bindHow = b.bindHow)
        if (m.cls == null) m = m.copy(cls = b.cls)
        if (b.friends.isNotEmpty()) {
            m = m.copy(friends = (a.friends + b.friends).groupBy { it.name.lowercase() }
                .map { (_, g) -> g.maxByOrNull { it.lastOnline ?: LocalDateTime.MIN }!! })
        }
        return m
    }

    /** All characters from all files. Same name on another server is someone else. */
    fun characters(files: List<SharedPc>, bankSlots: Int = Inventories.DEFAULT_BANK_SLOTS): List<CharacterStatus> {
        class Acc(val name: String) {
            var log: LogFacts? = null
            var inv: List<String>? = null; var invTime: LocalDateTime? = null; var invFrom: String? = null
            var book: List<Spell>? = null; var bookTime: LocalDateTime? = null
            var ini: List<String>? = null; var iniTime: LocalDateTime? = null
            val pcs = LinkedHashSet<String>()
        }
        val byKey = LinkedHashMap<String, Acc>()
        // Characters with a log first, so a file without a log joins the one with a server.
        val all = files.flatMap { f -> f.characters.map { f to it } }.sortedBy { if (it.second.log == null) 1 else 0 }
        for ((file, s) in all) {
            val server = s.log?.server ?: ""
            val key = if (server.isNotEmpty()) "${s.name.lowercase()}|${server.lowercase()}"
                      else byKey.keys.firstOrNull { it.startsWith("${s.name.lowercase()}|") } ?: "${s.name.lowercase()}|"
            val a = byKey.getOrPut(key) { Acc(s.name) }
            a.pcs.add(file.pc)
            s.log?.let { l -> a.log = a.log?.let { logs(it, l) } ?: l }
            if (s.inventory != null && s.inventoryTime != null && newer(s.inventoryTime, a.invTime)) {
                a.inv = s.inventory; a.invTime = s.inventoryTime; a.invFrom = file.pc
            }
            if (s.spellbook != null && s.spellbookTime != null && newer(s.spellbookTime, a.bookTime)) {
                a.book = s.spellbook; a.bookTime = s.spellbookTime
            }
            if (s.iniFriends != null && (a.ini == null || newer(s.iniTime, a.iniTime))) {
                a.ini = s.iniFriends; a.iniTime = s.iniTime
            }
        }
        return byKey.values.map { a ->
            CharacterStatus(
                name = a.name, log = a.log,
                inventory = a.inv?.let { Inventories.parse(it, bankSlots) }, inventoryTime = a.invTime, inventoryFrom = a.invFrom,
                spellbook = a.book, spellbookTime = a.bookTime,
                iniFriends = a.ini, pcs = a.pcs.toList(),
            )
        }.sortedWith(compareByDescending<CharacterStatus> { it.lastActivity ?: LocalDateTime.MIN }.thenBy { it.name.lowercase() })
    }

    /** Friend notes from every file: the newest for each name; an empty text means it was removed. */
    fun notes(files: List<SharedPc>): Map<String, Note> =
        files.flatMap { it.notes }.groupBy { it.name.lowercase() }
            .mapValues { (_, g) -> g.maxByOrNull { it.time ?: LocalDateTime.MIN }!! }
            .filterValues { it.text.isNotBlank() }
}

/** The lines of Name-Inventory.txt (Location, Name, ID, Count, Slots), read the way WhereEQ's InventoryParser does. */
object Inventories {
    /** P1999 has 8 bank slots; the file lists 16. */
    const val DEFAULT_BANK_SLOTS = 8

    private val container = Regex("^(General|Bank|SharedBank)(\\d+)(?:-Slot(\\d+))?$", RegexOption.IGNORE_CASE)

    private class Row(val loc: String, val name: String, val count: Int, val empty: Boolean)

    fun parse(lines: List<String>, bankSlots: Int = DEFAULT_BANK_SLOTS): Inventory {
        val rows = lines.mapNotNull { line ->
            val c = line.split('\t')
            if (c.size < 4 || c[0].equals("Location", true)) return@mapNotNull null
            val id = c[2].trim().toIntOrNull() ?: 0
            val name = c[1].trim()
            Row(c[0].trim(), name, c[3].trim().toIntOrNull() ?: 0, id == 0 && name.equals("Empty", true))
        }

        // Which top-level slots are bags (they have -SlotN rows), their names and free space.
        val bagSlots = HashMap<String, IntArray>()
        for (r in rows) {
            val m = container.matchEntire(r.loc) ?: continue
            if (m.groupValues[3].isEmpty()) continue
            val top = (m.groupValues[1] + m.groupValues[2]).lowercase()
            val t = bagSlots.getOrPut(top) { IntArray(2) }
            t[0]++
            if (r.empty) t[1]++
        }
        val bagNames = HashMap<String, String>()
        for (r in rows) if (bagSlots.containsKey(r.loc.lowercase())) bagNames[r.loc.lowercase()] = r.name

        val items = ArrayList<Item>()
        var bagTotal = 0; var bagFree = 0; var bankTotal = 0; var bankFree = 0
        fun count(area: Area, empty: Boolean) {
            when (area) {
                Area.Inventory -> { bagTotal++; if (empty) bagFree++ }
                Area.Bank -> { bankTotal++; if (empty) bankFree++ }
                else -> {}
            }
        }

        for (r in rows) {
            val m = container.matchEntire(r.loc)
            val area: Area
            val where: String
            var isBag = false
            if (m != null) {
                val kind = m.groupValues[1].lowercase()
                if (kind == "sharedbank") continue // P1999 has no shared bank
                val n = m.groupValues[2]
                val slot = m.groupValues[3]
                area = if (kind == "general") Area.Inventory else Area.Bank
                if (area == Area.Bank && n.toInt() > bankSlots) continue
                val top = (m.groupValues[1] + n).lowercase()
                val label = if (kind == "general") "Bag $n" else "Bank $n"
                if (slot.isNotEmpty()) {
                    val bn = bagNames[top].orEmpty()
                    where = (if (bn.isNotEmpty()) "$label ($bn)" else label) + ", slot $slot"
                    count(area, r.empty)
                } else {
                    isBag = bagSlots.containsKey(top)
                    where = if (kind == "general") "Inventory slot $n" else label
                    if (!isBag) count(area, r.empty)
                }
            } else if (r.loc.equals("Held", true) || r.loc.equals("Cursor", true)) {
                area = Area.Cursor; where = "Cursor"
            } else {
                area = Area.Equipped; where = r.loc
            }
            if (r.empty) continue
            val bs = if (isBag) bagSlots[r.loc.lowercase()] else null
            items.add(Item(r.name, maxOf(r.count, 1), area, where, isBag, bs?.get(0) ?: 0, bs?.get(1) ?: 0))
        }
        return Inventory(items, bagTotal, bagFree, bankTotal, bankFree)
    }
}
