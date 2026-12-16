using System.IO;
using System.Text.Json;

namespace WhereEQ.Services;

/// <summary>A note typed in game with "$friend Somebody great healer". An empty <see cref="Text"/> is a removed note:
/// it's kept so that an older copy of the note (another log, a re-read) can't bring it back.</summary>
public sealed record FriendNote(string Name, string Text, DateTime Time);

/// <summary>
/// Notes about friends, shared by all characters. Kept in their own file (friendnotes.json next to settings.json)
/// instead of the log state: they're typed by hand, so they must outlive a deleted or rotated log. The newest note
/// for a name wins, so reading the same lines twice, or logs in any order, gives the same result.
/// </summary>
public static class FriendNotes
{
    private static readonly object Lock = new();
    private static Dictionary<string, FriendNote>? _notes;

    private static string FilePath => Path.Combine(Settings.AppDataDir, "friendnotes.json");

    /// <summary>Goes up with every change (part of DataStore.Signature, so the Friends tab refreshes at once).</summary>
    public static int Revision { get; private set; }

    /// <summary>Records a note (empty text removes it). Returns false if a newer one is already there.</summary>
    public static bool Set(string name, string text, DateTime time)
    {
        lock (Lock)
        {
            var notes = Load();
            if (notes.TryGetValue(name, out var old) && old.Time >= time && !(old.Time == time && old.Text != text)) return false;
            notes[name] = new FriendNote(name, text, time);
            Revision++;
            Save(notes);
            return true;
        }
    }

    /// <summary>Takes over a note from another PC (<see cref="SharedFolder"/>) if it's newer than ours.</summary>
    public static void Merge(FriendNote n)
    {
        if (string.IsNullOrEmpty(n?.Name)) return;
        lock (Lock)
        {
            var notes = Load();
            if (notes.TryGetValue(n.Name, out var old) && old.Time >= n.Time) return;
            notes[n.Name] = n with { Text = n.Text ?? "" };
            Revision++;
            Save(notes);
        }
    }

    /// <summary>Everything, including removed notes, to share with other PCs.</summary>
    public static List<FriendNote> Export()
    {
        lock (Lock) return Load().Values.OrderBy(n => n.Name, StringComparer.OrdinalIgnoreCase).ToList();
    }

    /// <summary>Every current note, by friend name (any capitalization).</summary>
    public static Dictionary<string, FriendNote> All()
    {
        lock (Lock)
            return Load().Values.Where(n => n.Text.Length > 0).ToDictionary(n => n.Name, StringComparer.OrdinalIgnoreCase);
    }

    private static Dictionary<string, FriendNote> Load()
    {
        if (_notes != null) return _notes;
        var notes = new Dictionary<string, FriendNote>(StringComparer.OrdinalIgnoreCase);
        try
        {
            if (File.Exists(FilePath))
                foreach (var n in JsonSerializer.Deserialize<List<FriendNote>>(File.ReadAllText(FilePath)) ?? new())
                    if (!string.IsNullOrEmpty(n?.Name)) notes[n.Name] = n with { Text = n.Text ?? "" };
        }
        catch (JsonException)
        {
            // Unreadable: start over, but keep the file so nothing typed is lost for good.
            try { File.Copy(FilePath, FilePath + ".bad", overwrite: true); } catch { /* not fatal */ }
        }
        // Can't be opened right now: the IOException goes to DataStore.LoadFile, which tries again. Starting from an
        // empty list here would overwrite the notes.
        return _notes = notes;
    }

    private static void Save(Dictionary<string, FriendNote> notes)
    {
        try
        {
            // Write beside it, then swap, so a crash can't leave half a file.
            var tmp = FilePath + ".tmp";
            File.WriteAllText(tmp, JsonSerializer.Serialize(notes.Values.OrderBy(n => n.Name, StringComparer.OrdinalIgnoreCase),
                                                           new JsonSerializerOptions { WriteIndented = true }));
            File.Move(tmp, FilePath, overwrite: true);
        }
        catch { /* not fatal: still in memory, saved with the next note */ }
    }
}
