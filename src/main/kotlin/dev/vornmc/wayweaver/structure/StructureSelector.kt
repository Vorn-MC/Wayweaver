package dev.vornmc.wayweaver.structure

import dev.vornmc.wayweaver.Wayweaver
import net.minecraft.core.Holder
import net.minecraft.core.registries.Registries
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.server.level.ServerLevel
import net.minecraft.tags.TagKey
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement

class StructureSelector private constructor(private val rawEntries: List<String>) {
    data class Entry(
        val structureId: String,
        val structure: Structure,
        val placement: RandomSpreadStructurePlacement,
        val holder: Holder<Structure>
    )

    fun resolve(level: ServerLevel): List<Entry> {
        val registry = level.registryAccess().lookupOrThrow(Registries.STRUCTURE)
        val state = level.chunkSource.generatorState
        val resolved = LinkedHashMap<Identifier, Holder<Structure>>()

        for (token in rawEntries) {
            if (token.startsWith("#")) {
                val id = parseIdentifier(token.substring(1))
                if (id == null) {
                    Wayweaver.LOGGER.warn("[Wayweaver] Ignoring invalid structure tag: {}", token)
                    continue
                }
                val tagKey = TagKey.create(Registries.STRUCTURE, id)
                val tag = registry.get(tagKey).orElse(null)
                if (tag == null) {
                    Wayweaver.LOGGER.warn("[Wayweaver] Unknown structure tag: {}", token)
                    continue
                }
                for (holder in tag) {
                    holder.unwrapKey().ifPresent { key -> resolved.putIfAbsent(key.identifier(), holder) }
                }
            } else {
                val id = parseIdentifier(token)
                if (id == null) {
                    Wayweaver.LOGGER.warn("[Wayweaver] Ignoring invalid structure ID: {}", token)
                    continue
                }
                val key = ResourceKey.create(Registries.STRUCTURE, id)
                val holder = registry.get(key).orElse(null)
                if (holder == null) {
                    Wayweaver.LOGGER.warn("[Wayweaver] Unknown structure ID: {}", token)
                    continue
                }
                resolved.putIfAbsent(id, holder)
            }
        }

        val entries = ArrayList<Entry>()
        for ((id, holder) in resolved) {
            for (placement in state.getPlacementsForStructure(holder)) {
                if (placement is RandomSpreadStructurePlacement) {
                    entries.add(Entry(id.toString(), holder.value(), placement, holder))
                }
            }
        }
        return entries
    }

    companion object {
        fun parse(configValue: String?): StructureSelector {
            if (configValue.isNullOrBlank()) return StructureSelector(listOf("#minecraft:village"))
            val cleaned = configValue.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            return StructureSelector(cleaned.ifEmpty { listOf("#minecraft:village") })
        }

        private fun parseIdentifier(raw: String): Identifier? {
            val normalized = if (raw.contains(':')) raw else "minecraft:$raw"
            return Identifier.tryParse(normalized)
        }
    }
}
