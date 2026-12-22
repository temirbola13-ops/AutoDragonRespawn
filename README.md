# AutoDragonRespawn 1.0.0

Paper 1.21.11 / Java 21.

## Features
- Configurable interval or daily schedule mode.
- Persistent countdown state in data.yml.
- Configurable TextDisplay hologram with live countdown.
- Admin GUI: pause/resume, reset and manual dragon spawn.
- Configurable countdown notifications.
- Dragon kill statistics and /dragon top.
- Multiple configured End worlds.
- Commands: /dragon time, menu, top, respawn, reset, pause, resume, settime, reload, kill.

## Configuration
Edit config.yml. Set the actual End world name in respawn.worlds and hologram.world.
For schedule mode set respawn.mode to SCHEDULE and add times in HH:mm format.

## Build
GitHub Actions builds the plugin with Java 21 and Maven. Download the JAR from Actions artifacts.