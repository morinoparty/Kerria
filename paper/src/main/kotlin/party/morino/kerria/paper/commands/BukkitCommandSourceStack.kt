package party.morino.kerria.paper.commands

import com.mojang.brigadier.LiteralMessage
import com.mojang.brigadier.exceptions.CommandSyntaxException
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType
import io.papermc.paper.command.brigadier.CommandSourceStack
import net.kyori.adventure.text.ComponentLike
import org.bukkit.Location
import org.bukkit.command.BlockCommandSender
import org.bukkit.command.CommandSender
import org.bukkit.entity.Entity
import org.bukkit.entity.Player

/**
 * Bukkit の [CommandSender] を Paper の [CommandSourceStack] として扱うための最小限の実装
 *
 * Paper のコマンド API（Brigadier）を使えないサーバーでは、Cloud の
 * `LegacyPaperCommandManager`（Bukkit のコマンドマップ）でコマンドを登録する。
 * コマンドの実装は [CommandSourceStack] を受け取るため、送信者をこのクラスで包んで渡す。
 *
 * @param sender コマンドの送信者
 * @param executorOverride [withExecutor] で差し替えた実行者（未指定なら送信者自身）
 * @param locationOverride [withLocation] で差し替えた位置（未指定なら送信者の位置）
 */
@Suppress("UnstableApiUsage")
class BukkitCommandSourceStack(
    private val sender: CommandSender,
    private val executorOverride: Entity? = null,
    private val locationOverride: Location? = null,
) : CommandSourceStack {
    override fun getSender(): CommandSender = sender

    override fun getExecutor(): Entity? = executorOverride ?: sender as? Entity

    override fun getLocation(): Location =
        locationOverride
            ?: executor?.location
            ?: (sender as? BlockCommandSender)?.block?.location
            ?: sender.server.worlds
                .first()
                .spawnLocation

    override fun getPlayerOrThrow(): Player = executor as? Player ?: throw notFound("A player is required")

    override fun getEntityOrThrow(): Entity = executor ?: throw notFound("An entity is required")

    override fun withLocation(location: Location): CommandSourceStack =
        BukkitCommandSourceStack(
            sender = sender,
            executorOverride = executorOverride,
            locationOverride = location,
        )

    override fun withExecutor(executor: Entity): CommandSourceStack =
        BukkitCommandSourceStack(
            sender = sender,
            executorOverride = executor,
            locationOverride = locationOverride,
        )

    override fun sendReply(message: ComponentLike) = sender.sendMessage(message)

    override fun sendSuccess(
        message: ComponentLike,
        allowInformingAdmins: Boolean,
    ) = sender.sendMessage(message)

    override fun sendFailure(message: ComponentLike) = sender.sendMessage(message)

    private fun notFound(message: String): CommandSyntaxException {
        val type = SimpleCommandExceptionType(LiteralMessage(message))
        return type.create()
    }
}
