# SOLCards

[Русский](README.md) · **English**

**An offline Android app for notes and journals with a calendar, color-coded cards, Markdown and quantity tables.**

![Android](https://img.shields.io/badge/Android-8.0%2B-24754C) ![Kotlin](https://img.shields.io/badge/Kotlin-1.9.24-7450BB) ![Version](https://img.shields.io/badge/Version-2.0.0-326BC1) ![APK](https://img.shields.io/badge/APK-2.82_MB-D88B11) [![License](https://img.shields.io/badge/License-Apache_2.0-24754C)](LICENSE)

[**Download SOLCards 2.0.0 for Android (APK)**](https://github.com/krylovolegv/SOLCards/releases/download/v2.0.0/SOLCards-2.0.0.apk) · [Published releases](https://github.com/krylovolegv/SOLCards/releases)

| Notes | Editor | Quantities |
|:---:|:---:|:---:|
| ![Notes](docs/grid.png) | ![Editor](docs/editor.png) | ![Quantities](docs/table.png) |

*SOLCards screens rendered with sample data in Robolectric on Android 14.*

## Journals

Tap **+** and choose **Тренировки** (workouts), **Приём лекарств** (medication log) or **Свой шаблон** (custom journal). Pick a date to see its weekday. Open the same card to reuse previous item names, units and quantities.

| Workouts | Recent exercises | Medication log |
|:---:|:---:|:---:|
| ![Workouts](docs/sport.png) | ![Recent exercises](docs/catalog.png) | ![Medication log](docs/meds.png) |

- Set a decimal increment for the workout or custom journal controls. Tap a name to edit or delete the entry.
- Enter medication names, quantities and times manually. Mark an entry to record the actual time. The app does not calculate doses.
- Choose weekdays and an end date up to one year away to create individual entries. Editing or deleting one affects only its own day. Use **⋮** to copy the previous day's entries without their completion marks, review weekly totals or jump to days with entries.
- Use the bell to enable optional local notifications for a medication journal. Android may delay them. Notifications omit medication names and quantities. Enable them again after moving to another device.

[Creation menu](docs/create.png) · [Quantity and step controls](docs/quantity.png)

## Notes

- Switch between a two-column grid and a list. Pin notes and choose from six colors.
- Write Markdown, keep checklists and preview formatted text.
- Organize notes with folders, favorites and the archive. Search locally with SQLite FTS4.
- Choose the light, dark or system theme. The interface includes Russian and English text.

## Quantity tables

Tap **Таблица → + Строка** in the editor. Enter an item, quantity and unit. Choose a suggested unit or type your own.

| Selected | Item | Quantity | Unit |
|:---:|---|---:|:---|
| ☑ | Cable | 12.5 | m |
| ☐ | Socket | 8 | pcs |
| ☑ | Wire | 3.7 | m |
| ☐ | Paint | 2.5 | L |

The selected rows total **16.2 m**. Tap **Прибавить** and enter `0.1` to add 0.1 m to each selected row. The total becomes **16.4 m**. The socket and paint quantities stay the same.

Totals are grouped by unit. Bulk addition works on rows with matching units. Both decimal points and commas are accepted. You can save one editable quantity table per note in Markdown.

## Moving from Google Keep

1. In [Google Takeout](https://takeout.google.com/), deselect everything and select only Keep.
2. Request a one-time ZIP export. Download every part to your phone and leave enough space for temporary copies and attachments.
3. Open **Настройки → Импорт из Google Keep → Выбрать ZIP**. Select all parts together without unzipping them.
4. Check the report and your imported notes before removing any originals.

The importer reads text, checklists, timestamps, pinned and archived status, trash flags if present, supported images and audio. Labels become text and colors map to the SOLCards palette. Reimporting the same archive skips existing entries and preserves local edits. Renamed files in a new export may create duplicates.

There is no ongoing sync. Reminders, sharing permissions and revision history are not imported. Individual JSON files over 1 MiB and attachments over 128 MiB are skipped.

## Storage and privacy

Notes are stored locally. Optional features include biometric app lock, plain JSON backups and password-protected AES-256-GCM backups. **Keep the original Takeout archives.** SOLCards backups omit media files and card colors.

The optional AI assistant sends requests to the model endpoint you configure.

## Installation and development

Open `SOLCards-2.0.0.apk` on Android 8.0 or later. The package ID remains `com.lightnotes.cards` for updates from SOLCards 1.4.1 or LightCards 1.4.0. Back up your notes before updating. The release APK SHA-256 is below.

```text
80B30CABA7012D3A0B380255C1B11F59925889DF4D2B3A4489B907C299B4339B
```

Build with JDK 17, Android SDK Platform 35, Build Tools 35.0.0 and the included Gradle 8.10.2 wrapper. On Windows use a project path with ASCII characters.

| Platform | Command |
|---|---|
| Windows PowerShell | `.\gradlew.bat :app:assembleRelease` |
| macOS / Linux | `bash gradlew :app:assembleRelease` |

Output goes to `app/build/outputs/apk/release/`. Local builds use a debug signing key and cannot update the distributed APK. The release key is not included.

Automated checks cover journals, quantity tables, Keep imports, search and backups. UI tests run under Robolectric on Android 14. This version has not yet been tested on a physical device.

## Roadmap

- [ ] Excel import and export, custom columns and formulas
- [ ] Voice entry, reminders for regular notes and home screen widgets
- [ ] Cross-device sync and full Russian localization

## Credits

Based on [LightNotes](https://github.com/mt1240405/LightNotes) by **mt1240405**. SOLCards adds calendar journals, quantity tables, Keep import, card colors, partial Russian localization and changes to the notes grid and editor. Distributed under the [Apache License 2.0](LICENSE).

