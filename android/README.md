# WhereEQ for Android

A phone viewer for WhereEQ's shared-folder sync file (`WhereEQ-<PC>-<id>.json`, written by the Windows app into a
Google Drive folder). It shows each character's level and %, class, zone and when last seen, bind point, guild,
bank platinum, free bag/bank slots, inventory (with a search across all characters), spellbook and friends with notes.

**It only reads the file.** It asks Android for read access alone and never writes anything to Google Drive.

## Use

1. Install the APK (from the `android-latest` release, or a workflow run's Artifacts).
2. Tap **Pick sync file** → in the picker open **Google Drive** → `WhereEQ` → `WhereEQ.json`. That one file has
   every PC's characters merged (newest fact wins). Picking the per-PC `WhereEQ-<PC>-….json` files also works; the app
   merges them the same way.
3. The app re-reads the files every time it opens, and on **Refresh**. How fresh the data is depends on Google
   Drive having synced the newest copy to the phone; each file shows when WhereEQ wrote it.

If WhereEQ starts a new file (new PC id), add it with **Add another sync file**; long-press a file to remove it.

## Code

- `core/` — plain Kotlin, no Android: `Json.kt` (small JSON reader), `Model.kt` (file format, merging, inventory
  reading ported from WhereEQ's `InventoryParser`). Can be compiled and tested on a PC with `kotlinc`.
- `Repo.kt` — picked file list (SharedPreferences, persisted read permission) and loading off the main thread.
- `MainActivity.kt` — character cards, item search, sync file list. `CharacterActivity.kt` — one character.
- No library dependencies; screens are built in code. Version comes from the workflow (`0.1.<run number>`).
