using WhereEQ.Services;

namespace WhereEQ.Models;

/// <summary>Everything known about one character, merged from inventory, spellbook, log and manual overrides.</summary>
public sealed class Character
{
    public required string Name { get; init; }
    public CharacterInventory? Inventory { get; set; }
    public List<SpellEntry>? Spellbook { get; set; }
    public DateTime? SpellbookTime { get; set; }
    public string? SpellbookPath { get; set; }
    public LogState? Log { get; set; }
    /// <summary>Friends list from Name_server.ini (authoritative when present).</summary>
    public List<string>? IniFriends { get; set; }
    public DateTime? IniTime { get; set; }
    public string? IniPath { get; set; }
    /// <summary>Hidden from every tab (Settings.HiddenCharacters); files are untouched.</summary>
    public bool Hidden { get; set; }

    /// <summary>Every file on this PC that WhereEQ knows for this character.</summary>
    public IEnumerable<string> Files =>
        new[] { Inventory?.FilePath, SpellbookPath, Log?.Path, IniPath }.OfType<string>().Where(f => f.Length > 0);

    /// <summary>Most recent change to any of this character's files (or log line).</summary>
    public DateTime? LastActivity =>
        new[] { Inventory?.SnapshotTime, SpellbookTime, Log?.LastLine, IniTime }.Max();
    public string LastActivityText => LastActivity is { } t ? Ago(t) : "";
    public string NameText => Hidden ? $"{Name} (hidden)" : Name;

    /// <summary>This character's friends: the .ini list if we have it, otherwise what the log shows.</summary>
    public IEnumerable<string> FriendNames =>
        IniFriends ?? Log?.Friends.Select(f => f.Name) ?? Enumerable.Empty<string>();
    public string FriendsSource => IniFriends != null ? ".ini" : Log?.Friends.Count > 0 ? "log" : "";
    public CharacterOverride? Override { get; set; }
    /// <summary>Class guessed from the spellbook when nothing better is known.</summary>
    public string? GuessedClass { get; set; }

    public string? Class => Log?.Class ?? Override?.Class ?? GuessedClass;

    public string ClassSource =>
        Log?.Class != null ? "log (/who)" :
        Override?.Class != null ? "manual" :
        GuessedClass != null ? "spellbook guess" : "unknown";

    /// <summary>Level from the log, else manual, else the highest spell level in the book (a lower bound).</summary>
    public int? Level => Log?.Level ?? Override?.Level ?? SpellbookMaxLevel;

    public string LevelSource =>
        (Log?.Level != null ? (Log.LevelSeen is { } t ? $"log, {t:MMM d}" : "log") :
         Override?.Level != null ? "manual" :
         SpellbookMaxLevel != null ? "spellbook (minimum)" : "unknown") + XpTip;

    /// <summary>Percent into the current level from "$xp78" typed by this character, if it's still this level
    /// (a level gained since then makes it out of date).</summary>
    public int? XpPercent =>
        Log?.XpPercent is { } p && (Log.XpLevel == null || Log.XpLevel == Level) ? p : null;

    private string XpTip => XpPercent is not { } p ? "" :
        $"\n{p}% into level {Level}" + (Level >= 60 ? " (60 is the top level on P1999)" : $", {100 - p}% to {Level + 1}") +
        (Log?.XpSeen is { } s ? $" ($xp typed {s:MMM d, h:mm tt})" : "");

    /// <summary>Platinum in the bank from "$P10000" typed by this character.</summary>
    public long? BankPlat => Log?.BankPlat;
    public string BankPlatText => BankPlat is { } p ? p.ToString("N0") : "";
    public string BankPlatTip => BankPlat is { } p && Log?.BankPlatSeen is { } t
        ? $"{p:N0} platinum in the bank, from $P typed {t:MMM d, h:mm tt}"
        : "Type $P and the amount (e.g. $P10000) in any chat on this character to record platinum in the bank.";

    public int? SpellbookMaxLevel => Spellbook is { Count: > 0 } b ? b.Max(s => s.Level) : null;

    public string? Zone => Log?.Zone;
    public string GuildText => Log?.GuildSeen == null ? "" : Log.Guild ?? "(none)";
    public string GuildTip => Log?.GuildSeen is { } t
        ? $"From /who on {t:MMM d, h:mm tt}" : "Not in the log yet. /who yourself in game to record it.";
    public string BindText => Log?.BindZone is { } z ? z : "";
    public string BindTip => Log?.BindZone == null ? "Not in the log yet. In game, type /char to show your bind point."
        : $"{(Log.BindHow == "/charinfo" ? "Reported by /char" : "Bound while in this zone")}{(Log.BindSeen is { } t ? $" on {t:MMM d, h:mm tt}" : "")}";
    public DateTime? LastSeen => Log?.LastLine;

    public string ClassText => Class ?? "?";
    public string LevelText => Level is not { } l ? "?" : XpPercent is { } p ? $"{l} ({p}%)" : l.ToString();
    public string BagsText => Inventory is { } i ? $"{i.BagSlotsFree} / {i.BagSlotsTotal}" : "";
    public string BankText => Inventory is { } i ? $"{i.BankSlotsFree} / {i.BankSlotsTotal}" : "";
    public string InventoryAge => Inventory is { } i ? Ago(i.SnapshotTime) : "no file";
    public string SpellbookAge => SpellbookTime is { } t ? Ago(t) : "no file";
    public string LastSeenText => LastSeen is { } t ? Ago(t) : "no log";

    public static string Ago(DateTime t)
    {
        var d = DateTime.Now - t;
        if (d.TotalMinutes < 1) return "just now";
        if (d.TotalHours < 1) return $"{(int)d.TotalMinutes}m ago";
        if (d.TotalDays < 1) return $"{(int)d.TotalHours}h ago";
        if (d.TotalDays < 60) return $"{(int)d.TotalDays}d ago";
        return t.ToString("yyyy-MM-dd");
    }
}
