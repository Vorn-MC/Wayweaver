# Wayweaver

Wayweaver is a Fabric mod for Minecraft 26.1.2 that plans scenic, terrain-following roads between villages and structures.

The codebase includes terrain sampling, road-network planning, pathfinding, bridge and tunnel generation, and roadside decorations such as lampposts, waypoints and distance signs. The mod is in early development and is not yet feature-complete.

## Requirements

| Component | Version |
| --- | --- |
| Minecraft | 26.1.2 |
| Fabric Loader | 0.20.1+ |
| Fabric API | 0.155.5+26.1.2 |
| Fabric Language Kotlin | 1.14.4+ |
| Java | 25 |

## Build

```bash
./gradlew build
```

The mod jar is written to `build/libs/`.

## Mod ID

The mod ID stays `roads` so existing worlds and configuration files keep working after the rename to Wayweaver.

## Licence

CC0-1.0. See [LICENSE](LICENSE).
