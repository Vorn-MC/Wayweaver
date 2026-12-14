package dev.vornmc.wayweaver.graph

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.mojang.serialization.Codec
import net.minecraft.resources.Identifier
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.saveddata.SavedData
import net.minecraft.util.datafix.DataFixTypes
import net.minecraft.world.level.saveddata.SavedDataType

/**
 * Persists the whole network in one JSON string inside the level's SavedData.
 * A single string keeps the format forward/backward compatible: unknown fields
 * are ignored and missing fields fall back to Kotlin defaults.
 */
class RoadSavedData(val network: RoadNetwork = RoadNetwork()) : SavedData() {
    companion object {
        private val GSON: Gson = GsonBuilder().serializeSpecialFloatingPointValues().create()
        private val ID = Identifier.fromNamespaceAndPath("wayweaver", "road_network")

        val CODEC: Codec<RoadSavedData> = Codec.STRING.xmap(
            { text ->
                val network = try {
                    GSON.fromJson(text, RoadNetwork::class.java) ?: RoadNetwork()
                } catch (_: Throwable) {
                    RoadNetwork()
                }
                RoadSavedData(network).also { it.network.rebuildRuntime() }
            },
            { data -> GSON.toJson(data.network) }
        )

        val TYPE: SavedDataType<RoadSavedData> =
            SavedDataType(ID, { RoadSavedData() }, CODEC, DataFixTypes.SAVED_DATA_MAP_DATA)

        fun get(level: ServerLevel): RoadSavedData = level.dataStorage.computeIfAbsent(TYPE)
    }
}
