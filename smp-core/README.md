# SMP Core

SMP Core is a standalone Paper plugin. It does not depend on LifestealCore, PvPCore, Vault, or another gameplay plugin. Its economy and gameplay data are stored inside the SMP Core plugin folder.

## Requirements

- Paper 26.2
- Java 25
- Maven 3.9+

## Build

Run `mvn -f smp-core/pom.xml clean package` from the repository root, or run `mvn clean package` inside this directory.

The output JAR is `target/SMP-Core-0.1.0.jar`.

## Included systems in 0.1.0

- Money and Rubies economy, player transfers, admin balance controls, and item worth lookup.
- Guild creation, invitations, membership, deposits, withdrawals, levels, and guild dungeon entry.
- Solo and guild dungeon wave arenas in an isolated generated world.
- Player bounties paid out when the target is defeated by another player.
- Player duels and guild duels with separate arenas and inventory/state snapshots.
- `/manage` dashboard, status, config reload, and a guarded one-time secondary-world reset.

All player-facing command feedback is English.

## Commands

- `/bal [player]`, `/rubies [player]`
- `/pay <player> <amount>`, `/payrubies <player> <amount>`
- `/eco <money|rubies> <give|take|set> <player> <amount>` (admin)
- `/worth [material]`
- `/guild create|invite|accept|leave|info|list|kick|deposit|withdraw|dungeon`
- `/dungeon <easy|normal|hard>`
- `/bounty list`, `/bounty set <player> <money|rubies> <amount>`
- `/duel <player>`, `/duel accept|deny|forfeit`
- `/gduel <guild>`, `/gduel accept|leave`
- `/manage`, `/manage status`, `/manage reload`, `/manage resetworlds confirm`

## Permissions

- `Member.SMP` — player commands (default: true).
- `Admin.SMP` — economy administration, guild administration bypass, and management menu (default: op).
- `Owner.SMP` — full access (default: op).

## World reset safety

World reset is disabled by default. It runs only when `world-reset.enabled` is true, only for names explicitly listed in `world-reset.worlds`, and only once. The server primary world, `world_nether`, `world_the_end`, and non-normal dimensions are protected. Each eligible world is copied into `plugins/SMP Core/backups/` before it is deleted and regenerated. Test this only with disposable secondary worlds and a separate server backup.

## Data

`balances.yml`, `guilds.yml`, `bounties.yml`, and `reset-state.yml` are owned by SMP Core in `plugins/SMP Core/`.
