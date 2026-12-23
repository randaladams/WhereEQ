using System.IO;
using System.Text.Json;
using System.Text.Json.Serialization;
using WhereEQ.Models;

namespace WhereEQ.Services;

/// <summary>One character as another PC knows it. No chat and no file paths: only the facts WhereEQ shows.</summary>
public sealed class SharedCharacter
{
    public string Name { get; set; } = "";
    /// <summary>Log facts (<see cref="LogState.Facts"/>): level, zone, bind, guild, $xp, $P, friends seen.</summary>
    public LogState? Log { get; set; }
    /// <summary>The lines of Name-Inventory.txt and when it was written.</summary>
    public List<string>? Inventory { get; set; }
    public DateTime? InventoryTime { get; set; }
    public List<SpellEntry>? Spellbook { get; set; }
    public DateTime? SpellbookTime { get; set; }
    public List<string>? IniFriends { get; set; }
    public DateTime? IniTime { get; set; }

    /// <summary>The inventory once parsed (with this PC's bank slot setting).</summary>
    [JsonIgnore] public CharacterInventory? Parsed { get; set; }
}

/// <summary>What one PC puts in the shared folder.</summary>
public sealed class SharedPc
{
    public int Format { get; set; } = 1;
    public string Pc { get; set; } = "";
    public string Id { get; set; } = "";
    public DateTime Written { get; set; }
    public List<FriendNote> Notes { get; set; } = new();
    public List<SharedCharacter> Characters { get; set; } = new();
}

/// <summary>
/// Shares characters and friend notes between PCs through an ordinary folder that Google Drive, OneDrive, Dropbox etc.
/// keeps in sync. Each PC writes only its own file (WhereEQ-PCNAME-id.json) and reads the others', so two PCs never
/// write the same file; DataStore merges, newest wins. A PC only ever writes what its own files say, never what it
/// read here. Polls instead of watching: cloud drives don't raise reliable file events. All file access is off the UI
/// thread, because a cloud file may have to be downloaded first.
/// Each PC also writes <see cref="CombinedName"/>: everything from all PCs merged, for the phone app, which then needs
/// only that one file. PCs never read it (so it can't feed back), and it's only rewritten when its content changes.
/// </summary>
public sealed class SharedFolder : IDisposable
{
    private static readonly TimeSpan Poll = TimeSpan.FromSeconds(15);
    /// <summary>Least time between writes: something changed / only "last seen" moved on.</summary>
    private static readonly TimeSpan WriteGap = TimeSpan.FromMinutes(2), QuietGap = TimeSpan.FromMinutes(10);
    private static readonly JsonSerializerOptions Json = new() { DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull };

    private readonly string _folder, _pc, _id;
    private readonly Func<List<SharedCharacter>> _local;
    private readonly Action _changed;
    private readonly object _io = new();
    private readonly Dictionary<string, (long Size, DateTime Time, SharedPc Data)> _read = new(StringComparer.OrdinalIgnoreCase);
    private readonly Timer _timer;
    private string? _lastKey;
    private DateTime? _lastLine;
    private DateTime _lastWrite = DateTime.MinValue;
    private string? _lastCombined;
    private bool _othersChanged = true;
    /// <summary>All PCs merged, for the phone. Doesn't match "WhereEQ-*.json", so PCs don't read it as another PC.</summary>
    public const string CombinedName = "WhereEQ.json";
    private volatile bool _disposed;
    private volatile bool _available = true;

    /// <summary>What the other PCs last shared. Replaced as a whole, never changed in place.</summary>
    public IReadOnlyList<SharedPc> Others { get; private set; } = Array.Empty<SharedPc>();

    /// <param name="local">This PC's own characters (called off the UI thread).</param>
    /// <param name="changed">Another PC's file brought something new.</param>
    public SharedFolder(string folder, string pc, string id, Func<List<SharedCharacter>> local, Action changed)
    {
        (_folder, _pc, _id, _local, _changed) = (folder, pc, id, local, changed);
        _timer = new Timer(_ => Tick(), null, Timeout.Infinite, Timeout.Infinite);
    }

    public void Start() => _timer.Change(0, Timeout.Infinite);

    private string OwnPath => Path.Combine(_folder, $"WhereEQ-{_pc}-{_id}.json");

    /// <summary>For the status bar: "shared with WORK-PC (2h ago)".</summary>
    public string Status => !_available ? "shared folder not available" :
        Others.Count == 0 ? "shared folder: no other PC yet" :
        "shared with " + string.Join(", ", Others.GroupBy(o => (o.Pc, o.Id))
            .Select(g => $"{g.Key.Pc} ({Character.Ago(g.Max(o => o.Written))})"));

    private void Tick()
    {
        try { Sync(); }
        finally
        {
            // One-shot timer, so a slow download never overlaps the next round.
            try { if (!_disposed) _timer.Change(Poll, Timeout.InfiniteTimeSpan); } catch (ObjectDisposedException) { }
        }
    }

    /// <summary>One round: read the other PCs' files, then write ours if it's due (or <paramref name="writeNow"/>).</summary>
    public void Sync(bool writeNow = false)
    {
        var news = false;
        lock (_io)
        {
            var was = _available;
            try
            {
                _available = Directory.Exists(_folder);
                if (_available)
                {
                    news = ReadOthers();
                    _othersChanged |= news;
                    var (chars, notes, wrote) = WriteOwn(writeNow);
                    if (wrote || _othersChanged) { WriteCombined(chars, notes); _othersChanged = false; }
                }
            }
            catch { _available = false; /* offline, locked, ...: next round tries again */ }
            news |= was != _available;
        }
        if (news && !_disposed) _changed();
    }

    private bool ReadOthers()
    {
        var changed = false;
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var f in new DirectoryInfo(_folder).EnumerateFiles("WhereEQ-*.json"))
        {
            if (f.FullName.Equals(OwnPath, StringComparison.OrdinalIgnoreCase)) continue;
            seen.Add(f.FullName);
            if (_read.TryGetValue(f.FullName, out var old) && old.Size == f.Length && old.Time == f.LastWriteTimeUtc) continue;
            try
            {
                using var fs = new FileStream(f.FullName, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
                if (JsonSerializer.Deserialize<SharedPc>(fs, Json) is not { } data) continue;
                foreach (var n in data.Notes) FriendNotes.Merge(n);
                _read[f.FullName] = (f.Length, f.LastWriteTimeUtc, data);
                changed = true;
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException or JsonException)
            {
                // Half-synced or busy: keep what we had, try again next round.
            }
        }
        foreach (var gone in _read.Keys.Where(k => !seen.Contains(k)).ToList()) { _read.Remove(gone); changed = true; }
        // A cloud drive's "conflicted copy" of our own file isn't another PC.
        if (changed) Others = _read.Values.Select(r => r.Data).Where(d => d.Id != _id || d.Pc != _pc).ToList();
        return changed;
    }

    /// <summary>Writes our own file if due. Returns what's ours either way, and whether it was written.</summary>
    private (List<SharedCharacter> Chars, List<FriendNote> Notes, bool Wrote) WriteOwn(bool now)
    {
        var chars = _local();
        var notes = FriendNotes.Export();
        if (chars.Count == 0)
        {
            // Our game folders aren't readable right now (or not set): don't wipe what we shared before.
            if (File.Exists(OwnPath))
            {
                try { chars = JsonSerializer.Deserialize<SharedPc>(File.ReadAllText(OwnPath), Json)?.Characters ?? new(); }
                catch (JsonException) { /* our own file is damaged: replace it */ }
            }
            if (chars.Count == 0 && notes.Count == 0) return (chars, notes, false);
        }

        // While playing, "last line" moves every second; that alone isn't worth uploading often.
        var lastLine = chars.Select(c => c.Log?.LastLine).Max();
        var times = chars.Select(c => c.Log?.LastLine).ToList();
        foreach (var c in chars) if (c.Log != null) c.Log.LastLine = null;
        var key = JsonSerializer.Serialize(new { notes, chars }, Json);
        for (var i = 0; i < chars.Count; i++) if (chars[i].Log is { } l) l.LastLine = times[i];

        if (key == _lastKey && lastLine == _lastLine) return (chars, notes, false);
        var gap = key != _lastKey ? WriteGap : QuietGap;
        if (!now && DateTime.UtcNow - _lastWrite < gap) return (chars, notes, false);

        var json = JsonSerializer.Serialize(new SharedPc { Pc = _pc, Id = _id, Written = DateTime.Now, Notes = notes, Characters = chars }, Json);
        // Written in place: swapping in a temp file would look like delete + new file to the cloud drive. A reader that
        // catches it half-written ignores it and tries again.
        File.WriteAllText(OwnPath, json);
        (_lastKey, _lastLine, _lastWrite) = (key, lastLine, DateTime.UtcNow);
        return (chars, notes, true);
    }

    /// <summary>Writes <see cref="CombinedName"/>: our characters merged with every other PC's, newest fact wins.</summary>
    private void WriteCombined(List<SharedCharacter> mine, List<FriendNote> notes)
    {
        var all = new Dictionary<string, SharedCharacter>(StringComparer.OrdinalIgnoreCase);
        foreach (var c in mine.Concat(Others.SelectMany(o => o.Characters)))
        {
            if (string.IsNullOrEmpty(c.Name)) continue;
            all[c.Name] = all.TryGetValue(c.Name, out var had) ? Combine(had, c) : c;
        }
        if (all.Count == 0 && notes.Count == 0) return;
        var pcs = new[] { _pc }.Concat(Others.Select(o => o.Pc)).Where(p => p.Length > 0)
                               .Distinct(StringComparer.OrdinalIgnoreCase).ToList();
        var data = new SharedPc
        {
            Pc = string.Join(" + ", pcs), Id = "combined",
            Notes = notes, Characters = all.Values.OrderBy(c => c.Name, StringComparer.OrdinalIgnoreCase).ToList(),
        };
        // Only when something in it changed: two PCs left running then don't keep overwriting each other's copy.
        var key = JsonSerializer.Serialize(data, Json);
        if (key == _lastCombined) return;
        data.Written = DateTime.Now;
        // In place, like our own file: the phone keeps its permission to the same Drive file.
        File.WriteAllText(Path.Combine(_folder, CombinedName), JsonSerializer.Serialize(data, Json));
        _lastCombined = key;
    }

    private static SharedCharacter Combine(SharedCharacter a, SharedCharacter b)
    {
        static bool Newer(DateTime? theirs, DateTime? ours) => theirs != null && (ours == null || theirs > ours);
        var m = new SharedCharacter
        {
            Name = a.Name,
            Log = a.Log == null ? b.Log : b.Log == null ? a.Log
                : a.Log.Server.Equals(b.Log.Server, StringComparison.OrdinalIgnoreCase) ? a.Log.MergedWith(b.Log)
                : Newer(b.Log.LastLine, a.Log.LastLine) ? b.Log : a.Log,
        };
        (m.Inventory, m.InventoryTime) = Newer(b.InventoryTime, a.InventoryTime) && b.Inventory != null
            ? (b.Inventory, b.InventoryTime) : (a.Inventory, a.InventoryTime);
        (m.Spellbook, m.SpellbookTime) = Newer(b.SpellbookTime, a.SpellbookTime) && b.Spellbook != null
            ? (b.Spellbook, b.SpellbookTime) : (a.Spellbook, a.SpellbookTime);
        (m.IniFriends, m.IniTime) = Newer(b.IniTime, a.IniTime) && b.IniFriends != null
            ? (b.IniFriends, b.IniTime) : (a.IniFriends, a.IniTime);
        return m;
    }

    /// <summary>Last write on the way out, so the other PC gets the end of this session.</summary>
    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        _timer.Dispose();
        // Don't let an unreachable cloud drive hang the app's exit.
        try { Task.Run(() => Sync(writeNow: true)).Wait(TimeSpan.FromSeconds(5)); } catch { /* not fatal */ }
    }
}
