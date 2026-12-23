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
/// The master copy of characters and friend notes: WhereEQ.json in a folder that Google Drive, OneDrive, Dropbox etc.
/// keeps in sync (no cloud API). The owner plays on one PC at a time (work, home); the phone app only reads the file.
/// Read first thing at startup (DataStore waits for it), merged into what this PC knows, and written back every few
/// minutes and last thing on exit. Every write re-reads the file first and merges, newest fact wins, so a copy that
/// Drive hadn't finished downloading yet can't make the other PC's changes disappear. Also reads the per-PC files older
/// builds wrote (WhereEQ-PC-id.json) and Drive's "conflicted copies" (WhereEQ (1).json); it never writes those.
/// Polls instead of watching: cloud drives don't raise reliable file events. All file access is off the UI thread,
/// because a cloud file may have to be downloaded first.
/// </summary>
public sealed class SharedFolder : IDisposable
{
    public const string MasterName = "WhereEQ.json";
    private static readonly TimeSpan Poll = TimeSpan.FromSeconds(15);
    /// <summary>Least time between writes: something changed / only "last seen" moved on.</summary>
    private static readonly TimeSpan WriteGap = TimeSpan.FromMinutes(2), QuietGap = TimeSpan.FromMinutes(10);
    private static readonly JsonSerializerOptions Json = new() { DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull };

    private readonly string _folder, _pc;
    private readonly Func<List<SharedCharacter>> _local;
    private readonly Action _changed;
    private readonly object _io = new();
    private readonly Dictionary<string, (long Size, DateTime Time, SharedPc Data)> _read = new(StringComparer.OrdinalIgnoreCase);
    private readonly Timer _timer;
    private string? _lastKey;
    private DateTime? _lastLine;
    private DateTime _lastWrite = DateTime.MinValue;
    private bool _sourcesChanged;
    private volatile bool _disposed, _available = true, _readOnce;

    /// <summary>Everything read from the folder: the master first, then old per-PC files and conflicted copies.
    /// Replaced as a whole, never changed in place.</summary>
    public IReadOnlyList<SharedPc> Others { get; private set; } = Array.Empty<SharedPc>();

    private string MasterPath => Path.Combine(_folder, MasterName);

    /// <param name="local">This PC's own characters (called off the UI thread).</param>
    /// <param name="changed">The folder brought something new.</param>
    public SharedFolder(string folder, string pc, Func<List<SharedCharacter>> local, Action changed)
    {
        (_folder, _pc, _local, _changed) = (folder, pc, local, changed);
        _timer = new Timer(_ => Tick(), null, Timeout.Infinite, Timeout.Infinite);
    }

    /// <summary>First thing: read the master, waiting at most <paramref name="limit"/> (Drive may be downloading it).
    /// After that, polls and writes in the background.</summary>
    public void Start(TimeSpan limit)
    {
        try { Task.Run(() => Sync(readOnly: true)).Wait(limit); } catch { /* the timer tries again */ }
        _timer.Change(0, Timeout.Infinite);
    }

    /// <summary>For the status bar: "Drive copy from HOME-PC, 2h ago".</summary>
    public string Status =>
        !_readOnce ? "waiting for the shared folder" :
        !_available ? "shared folder not available" :
        Others.FirstOrDefault(o => o.Id == "master") is { } m ? $"Drive copy from {m.Pc}, {Character.Ago(m.Written)}" :
        "Drive copy: none yet (written within a minute)";

    private void Tick()
    {
        try { Sync(); }
        finally
        {
            // One-shot timer, so a slow download never overlaps the next round.
            try { if (!_disposed) _timer.Change(Poll, Timeout.InfiniteTimeSpan); } catch (ObjectDisposedException) { }
        }
    }

    /// <summary>One round: read the folder, then write the master if it's due (or <paramref name="writeNow"/>).</summary>
    public void Sync(bool writeNow = false, bool readOnly = false)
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
                    news = Read();
                    if (!readOnly) WriteMaster(writeNow);
                }
            }
            catch { _available = false; /* offline, locked, ...: next round tries again */ }
            news |= was != _available || !_readOnce;
            _readOnce = true; // tried: from now on the status says what we found
        }
        if (news && !_disposed) _changed();
    }

    /// <summary>Reads every WhereEQ*.json that changed since last time. True if any did.</summary>
    private bool Read()
    {
        var changed = false;
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var f in new DirectoryInfo(_folder).EnumerateFiles("WhereEQ*.json"))
        {
            seen.Add(f.FullName);
            if (_read.TryGetValue(f.FullName, out var old) && old.Size == f.Length && old.Time == f.LastWriteTimeUtc) continue;
            try
            {
                using var fs = new FileStream(f.FullName, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
                if (JsonSerializer.Deserialize<SharedPc>(fs, Json) is not { } data) continue;
                var isMaster = f.FullName.Equals(MasterPath, StringComparison.OrdinalIgnoreCase);
                // Only the master counts as "the master"; a conflicted copy or old per-PC file is just more facts.
                data.Id = isMaster ? "master" : data.Id == "master" || data.Id == "combined" ? "copy" : data.Id;
                foreach (var n in data.Notes) FriendNotes.Merge(n);
                _read[f.FullName] = (f.Length, f.LastWriteTimeUtc, data);
                changed = true;
                if (!isMaster) _sourcesChanged = true; // fold it into the master at the next write
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException or JsonException)
            {
                // Half-synced or busy: keep what we had, try again next round.
            }
        }
        foreach (var gone in _read.Keys.Where(k => !seen.Contains(k)).ToList()) { _read.Remove(gone); changed = true; }
        if (changed)
            Others = _read.OrderBy(r => r.Key.Equals(MasterPath, StringComparison.OrdinalIgnoreCase) ? 0 : 1)
                          .Select(r => r.Value.Data).ToList();
        return changed;
    }

    private void WriteMaster(bool now)
    {
        var mine = _local();

        // While playing, "last line" moves every second; that alone isn't worth uploading often.
        var lastLine = mine.Select(c => c.Log?.LastLine).Max();
        var times = mine.Select(c => c.Log?.LastLine).ToList();
        foreach (var c in mine) if (c.Log != null) c.Log.LastLine = null;
        var key = JsonSerializer.Serialize(new { notes = FriendNotes.Export(), mine }, Json);
        for (var i = 0; i < mine.Count; i++) if (mine[i].Log is { } l) l.LastLine = times[i];

        var dirty = key != _lastKey || _sourcesChanged;
        if (!dirty && lastLine == _lastLine) return;
        if (!now && DateTime.UtcNow - _lastWrite < (dirty ? WriteGap : QuietGap)) return;

        // Merge into what's in the folder right now, not what we read at startup.
        Read();
        var all = new Dictionary<string, SharedCharacter>(StringComparer.OrdinalIgnoreCase);
        foreach (var c in Others.SelectMany(o => o.Characters).Concat(mine))
        {
            if (string.IsNullOrEmpty(c.Name)) continue;
            all[c.Name] = all.TryGetValue(c.Name, out var had) ? Combine(had, c) : c;
        }
        var notes = FriendNotes.Export(); // already holds every note read from the folder
        if (all.Count == 0 && notes.Count == 0) return;

        var data = new SharedPc
        {
            Pc = _pc, Id = "master", Written = DateTime.Now, Notes = notes,
            Characters = all.Values.OrderBy(c => c.Name, StringComparer.OrdinalIgnoreCase).ToList(),
        };
        // Written in place: swapping in a temp file would look like delete + new file to the cloud drive, and the phone
        // would lose its permission to it. A reader that catches it half-written ignores it and tries again.
        File.WriteAllText(MasterPath, JsonSerializer.Serialize(data, Json));
        var f = new FileInfo(MasterPath);
        _read[f.FullName] = (f.Length, f.LastWriteTimeUtc, data);
        Others = new[] { data }.Concat(Others.Where(o => o.Id != "master")).ToList();
        (_lastKey, _lastLine, _lastWrite, _sourcesChanged) = (key, lastLine, DateTime.UtcNow, false);
    }

    /// <summary>One character from two copies: each part from whichever saw it last.</summary>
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

    /// <summary>Last thing on the way out: make sure the master has this session.</summary>
    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        _timer.Dispose();
        // Don't let an unreachable cloud drive hang the app's exit.
        try { Task.Run(() => Sync(writeNow: true)).Wait(TimeSpan.FromSeconds(5)); } catch { /* not fatal */ }
    }
}
