# NorthCityDialog — Paper 1.21.4 RPG Dialogue Plugin

Standalone **Paper 1.21.4** plugin providing the **Urban Metro Noir** LuxDialogues-style HUD for **North City**, with full two-way integration with **Typewriter 0.8.0**.

## Build on GitHub Actions
1. Upload all files inside this ZIP into a clean GitHub repository.
2. Open **Actions** -> download **NorthCityDialog-Paper-1.21.4-JAR**.
3. Place `NorthCityDialog-1.0.0.jar` directly inside your server's **`/plugins/`** folder (NOT inside `/plugins/Typewriter/extensions/`).
4. Enable `NorthCity-Dialog-ResourcePack-1.21.4.zip` and run **`/ncdialog test`** in-game.

## Connecting with Typewriter 0.8.0
- **Open a dialogue from Typewriter:** Add a `Console Run Command` node with `ncdialog start %player_name% marcus` (or `ncdialog say %player_name% Officer_Marcus Hello!`).
- **Trigger Typewriter from a dialogue choice:** Add `tw trigger <entry_id> %player_name%` under any option's `commands:` list in `/plugins/NorthCityDialog/dialogues/*.yml`.
