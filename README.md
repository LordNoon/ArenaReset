# ArenaReset

Snapshots arenas, diffs off-thread, restores only changed blocks. Paper 1.21, Java 21.

Build: `gradlew build` → `build/libs`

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

Select past the floor and walls. Fire and lava outside the region aren't reset.

Currently only blocks can be restored, meaning item frames, paintings and armour stands can't be.

## API

`depend: [ArenaReset]`, main thread only.

```java
ArenaResetApi api = Bukkit.getServicesManager().load(ArenaResetApi.class);

api.startMatch("a1");                          // pauses timer
api.endMatch("a1").thenAccept(blocks -> {});   // clears flag, resets
api.reset("a1");
api.setTimer("a1", 300);                       // seconds, 0 = off
```

`ArenaResetEvent` fires after each reset.
