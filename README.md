# ArenaReset

Snapshots arenas, diffs off-thread, restores only changed blocks. Paper 1.21, Java 21.

![Arena reset demo](docs/demo.gif)

Build: `gradlew build` → `build/libs`

## Compatibility

Tested on Paper 1.21 (build 130) with:

- WorldGuard 7.0.12 + WorldEdit 7.3.9: resets work inside protected regions
- GrimAC 2.3.75: resets cause no flags

## Commands

Permission: `arenareset.admin`

```
/arena wand | pos1 | pos2
/arena create <name>
/arena save <name>          re-snapshot
/arena reset <name|all>
/arena start | end <name>   in-use flag, end resets
/arena set <name> timer <seconds|off>
/arena set <name> reset-on-start | clear-entities <true|false>
/arena info | delete <name>
/arena list
```

## Usage

1. Select a few blocks past the floor and walls. Fire and lava outside the region aren't reset.
2. Make the base (floor, outer walls) unbreakable, e.g. with WorldGuard. Leave only the fight area breakable.
3. `startMatch` when the fight begins.
4. When it ends, teleport players out, then call `endMatch`. Blocks can be restored on top of anyone still inside.
5. Send the next players in once the future completes or `ArenaResetEvent` fires.

- Don't run `/arena save` during a match. It saves the damage as the original.
- Always call `endMatch`, or the timer stays paused.
- `clear-entities` (on by default) removes items, projectiles, TNT and end crystals. Turn it off if the map uses crystals.
- Currently only blocks can be restored, meaning item frames, paintings and armour stands can't be.

WorldGuard example, with separate regions for the base and fight area:

```
/rg flag <base> tnt deny
/rg flag <base> other-explosion deny
/rg flag <base> creeper-explosion deny
/rg flag <fight> build allow
```

## API

`depend: [ArenaReset]`, main thread only.

```java
ArenaResetApi api = Bukkit.getServicesManager().load(ArenaResetApi.class);

api.startMatch("a1");                          // pauses timer
// teleport players out first
api.endMatch("a1").thenAccept(blocks -> {});   // clears flag, resets, runs when ready
api.reset("a1");
api.setTimer("a1", 300);                       // seconds, 0 = off
```

`ArenaResetEvent` fires after each reset.

## License

Source available, not open source. Copyright (c) 2026 LordNoon, all rights reserved.

Using the source or the plugin jar requires permission. Open an issue to ask.
