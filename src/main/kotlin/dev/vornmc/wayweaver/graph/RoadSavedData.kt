package dev.vornmc.wayweaver.graph

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.mojang.datafixers.util.Either
import com.mojang.serialization.Codec
import net.minecraft.resources.Identifier
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.saveddata.SavedData
import net.minecraft.util.datafix.DataFixTypes
import net.minecraft.world.level.saveddata.SavedDataType
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

/**
 * Persists the whole network as JSON inside the level's SavedData.
 * The JSON is stored as a byte array so large road networks are not limited by
 * the NBT string cap. Unknown fields are ignored and missing fields fall back
 * to Kotlin defaults.
 */
class RoadSavedData(val network: RoadNetwork = RoadNetwork()) : SavedData() {
    companion object {
        private val GSON: Gson = GsonBuilder().serializeSpecialFloatingPointValues().create()
        private val ID = Identifier.fromNamespaceAndPath("wayweaver", "road_network")

        // SavedData writes this value as one NBT string, which is capped at 65535 bytes.
        // New saves use a byte array and old string saves still decode.
        private val JSON_CODEC: Codec<String> = Codec.either(Codec.STRING, Codec.BYTE_BUFFER).xmap(
            { either -> either.map({ it }, { buffer -> StandardCharsets.UTF_8.decode(buffer.duplicate()).toString() }) },
            { text -> Either.right<String, ByteBuffer>(ByteBuffer.wrap(text.toByteArray(StandardCharsets.UTF_8))) }
        )

        val CODEC: Codec<RoadSavedData> = JSON_CODEC.xmap(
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
