# Changelog

## 2.0.0

- Rename the mod ID and data namespace from `roads` to `wayweaver`.
- Move Java and Kotlin sources to `dev.vornmc.wayweaver` and set the Maven group to `dev.vornmc`.
- Migrate the Groovy build to Kotlin DSL with `gradle/libs.versions.toml`.
- Write the configuration to `config/wayweaver/config.json` and copy a legacy `config/roads.json` once.
- Add `/wayweaver` as the primary command; keep `/roads` and `/settlementroads` as aliases.
- Add the reusable Fabric build and metadata lint callers.
- Add a 128 px mod icon, README, AGENTS.md and wiki pages.
- Include the settlement road generation, command suite and runtime hardening from the 1.0.0 development line.

## 1.0.0

- Initial Wayweaver release.
