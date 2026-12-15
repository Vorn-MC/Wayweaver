package dev.vornmc.wayweaver.command

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.ArgumentType
import com.mojang.brigadier.context.CommandContext
import dev.vornmc.wayweaver.config.RoadConfigStore
import dev.vornmc.wayweaver.network.RoadNetworkManager
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.network.chat.Component
import java.util.function.Predicate

object RoadCommands {
    private fun moderatorRequirement(): Predicate<CommandSourceStack> {
        return try {
            val permissionsClass = Class.forName("net.minecraft.server.permissions.Permissions")
            val permissionClass = Class.forName("net.minecraft.server.permissions.Permission")
            val checkClass = Class.forName("net.minecraft.server.permissions.PermissionCheck\$Require")
            val providerClass = Class.forName("net.minecraft.server.permissions.PermissionProviderCheck")
            val permission = permissionsClass.getField("COMMANDS_MODERATOR").get(null)
            val check = checkClass.getConstructor(permissionClass).newInstance(permission)
            @Suppress("UNCHECKED_CAST")
            providerClass.getConstructor(Class.forName("net.minecraft.server.permissions.PermissionCheck"))
                .newInstance(check) as Predicate<CommandSourceStack>
        } catch (_: Throwable) {
            Predicate { source ->
                try {
                    source.javaClass.methods.first { it.name == "hasPermission" && it.parameterCount == 1 }
                        .invoke(source, 2) as Boolean
                } catch (_: Throwable) {
                    false
                }
            }
        }
    }

    private fun boolArgument(): ArgumentType<Boolean> = try {
        Class.forName("net.minecraft.commands.arguments.BooleanArgument")
            .getMethod("bool").invoke(null) as ArgumentType<Boolean>
    } catch (_: Throwable) {
        com.mojang.brigadier.arguments.BoolArgumentType.bool()
    }

    private fun longArgument(): ArgumentType<Long> = try {
        Class.forName("net.minecraft.commands.arguments.LongArgument")
            .getMethod("longArg", Long::class.javaPrimitiveType).invoke(null, 0L) as ArgumentType<Long>
    } catch (_: Throwable) {
        com.mojang.brigadier.arguments.LongArgumentType.longArg(0)
    }

    fun register(dispatcher: CommandDispatcher<CommandSourceStack>) {
        dispatcher.register(
            Commands.literal("wayweaver")
                .requires(moderatorRequirement())
                .then(Commands.literal("status").executes { ctx ->
                    val manager = manager(ctx) ?: return@executes 0
                    manager.statusLines().forEach { send(ctx, it) }
                    1
                })
                .then(Commands.literal("settlements").executes { ctx ->
                    val manager = manager(ctx) ?: return@executes 0
                    val lines = manager.settlementLines()
                    if (lines.isEmpty()) send(ctx, "No settlements discovered yet")
                    lines.take(80).forEach { send(ctx, it) }
                    if (lines.size > 80) send(ctx, "... and ${lines.size - 80} more")
                    1
                })
                .then(Commands.literal("nearest").executes { ctx ->
                    val manager = manager(ctx) ?: return@executes 0
                    val pos = ctx.source.position
                    val nearest = manager.network.allSettlements().minByOrNull { node ->
                        val dx = node.x - pos.x
                        val dz = node.z - pos.z
                        dx.toDouble() * dx + dz.toDouble() * dz
                    }
                    if (nearest == null) {
                        send(ctx, "No settlements discovered yet")
                        0
                    } else {
                        val dist = kotlin.math.sqrt(
                            (nearest.x - pos.x).toDouble() * (nearest.x - pos.x) +
                                (nearest.z - pos.z).toDouble() * (nearest.z - pos.z)
                        ).toInt()
                        val roads = manager.network.segmentsForNode(nearest.id).count { !it.isFailed }
                        send(ctx, "Nearest settlement: ${nearest.structureType} at (${nearest.x}, ${nearest.y}, ${nearest.z}) - $dist blocks away ($roads connected roads)")
                        1
                    }
                })
                .then(Commands.literal("list").executes { ctx ->
                    val manager = manager(ctx) ?: return@executes 0
                    val lines = manager.roadLines()
                    if (lines.isEmpty()) send(ctx, "No roads planned yet")
                    lines.take(80).forEach { send(ctx, it) }
                    if (lines.size > 80) send(ctx, "... and ${lines.size - 80} more")
                    1
                })
                .then(Commands.literal("generate").executes { ctx ->
                    val manager = manager(ctx) ?: return@executes 0
                    if (manager.forceGenerateNow()) {
                        send(ctx, "Pathfinding queued")
                        1
                    } else {
                        send(ctx, "No planned road to generate")
                        0
                    }
                })
                .then(Commands.literal("rescan")
                    .executes { ctx ->
                        val manager = manager(ctx) ?: return@executes 0
                        manager.rescan(false)
                        send(ctx, "Rescanning settlements")
                        1
                    }
                    .then(Commands.argument("clear", boolArgument())
                        .executes { ctx ->
                            val manager = manager(ctx) ?: return@executes 0
                            val clear = ctx.getArgument("clear", Boolean::class.javaObjectType)
                            manager.rescan(clear)
                            send(ctx, if (clear) "Network cleared, rescanning" else "Rescanning settlements")
                            1
                        })
                )
                .then(Commands.literal("clear")
                    .then(Commands.literal("confirm").executes { ctx ->
                        val manager = manager(ctx) ?: return@executes 0
                        manager.clearNetwork()
                        send(ctx, "Road network cleared")
                        1
                    })
                )
                .then(Commands.literal("reload").executes { ctx ->
                    val manager = manager(ctx) ?: return@executes 0
                    RoadConfigStore.reload()
                    manager.reloadConfig()
                    send(ctx, "Configuration reloaded")
                    1
                })
                .then(Commands.literal("save").executes { ctx ->
                    val manager = manager(ctx) ?: return@executes 0
                    manager.save()
                    send(ctx, "Road network saved")
                    1
                })
                .then(Commands.literal("debug")
                    .then(Commands.argument("id", longArgument())
                        .executes { ctx ->
                            val manager = manager(ctx) ?: return@executes 0
                            manager.debugSegment(ctx.getArgument("id", Long::class.javaObjectType)).forEach { send(ctx, it) }
                            1
                        })
                )
                .then(Commands.literal("deletenear").executes { ctx ->
                    val manager = manager(ctx) ?: return@executes 0
                    val player = ctx.source.player
                    if (player == null) {
                        send(ctx, "Run this as a player")
                        0
                    } else {
                        val pos = player.blockPosition()
                        if (manager.deleteNearestRoad(pos.x, pos.z)) {
                            send(ctx, "Nearest road deleted")
                            1
                        } else {
                            send(ctx, "No road within 128 blocks")
                            0
                        }
                    }
                })
        )
    }

    private fun manager(ctx: CommandContext<CommandSourceStack>): RoadNetworkManager? {
        val manager = RoadNetworkManager.get(ctx.source.level)
        if (manager == null) send(ctx, "Road network is not available in this dimension")
        return manager
    }

    private fun send(ctx: CommandContext<CommandSourceStack>, message: String) {
        ctx.source.sendSuccess({ Component.literal(message) }, false)
    }
}
