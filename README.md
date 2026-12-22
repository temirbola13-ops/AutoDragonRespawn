# AutoDragonRespawn 0.1.0 (preview)

Paper 1.21.11 / Java 21.

## Implemented in this preview
- Configurable interval timer (seconds).
- Timer state persisted in `data.properties`.
- Ender Dragon death detection in configured worlds.
- Dragon spawn attempt when timer reaches zero.
- `/dragon`, `time`, `respawn`, `reset`, `settime`, `pause`, `resume`, `kill`, `reload`.

## Not implemented yet
Schedule mode, holograms, GUI, configurable messages.yml integration, announcements at all requested thresholds, kill statistics/top, Vault rewards, PlaceholderAPI placeholders, and per-world independent timers.

## Install
Copy the JAR from the GitHub Actions artifact into `plugins/`, then restart the Paper server.
Set the exact End world name in `plugins/AutoDragonRespawn/config.yml`.

## Build
GitHub Actions builds with Java 21 and Maven on every push.