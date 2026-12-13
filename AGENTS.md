# AGENTS.md — Vorn-MC/Roads

Fabric mod for Minecraft 26.1.2, written in Java and Kotlin.

## Organisation-wide instructions

Read [Vorn-MC/.github/AGENTS.md](https://github.com/Vorn-MC/.github/blob/main/AGENTS.md) first. The shared rules apply here, especially:

- English only in code, comments, commit messages and documentation.
- Small, focused commits.
- Push the working branch after every commit so CI runs early.
- Never push directly to `main`; open the pull request early so each push triggers CI.

This file only adds repository-specific details.

## Layout

| Path | Purpose |
| --- | --- |
| `src/main/java`, `src/main/kotlin` | Mod sources |
| `src/main/resources/data/roads` | Data pack files |
| `build.gradle`, `gradle.properties` | Build logic and versions |

## Build and check

```bash
./gradlew build
```

There is no CI workflow yet, so run the build locally before pushing.

## Rules

- Keep `gradle.properties` in sync with the Minecraft and loader versions the mod targets.
- Do not commit `build/`, `run/`, `.gradle/` or IDE files.
