package party.morino.kerria.velocity.command

import com.velocitypowered.api.command.SimpleCommand
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import party.morino.kerria.velocity.economy.CrossServerEconomy
import java.math.BigDecimal
import java.util.UUID

/**
 * Velocity 側の `/vkerria` コマンド
 *
 * `balance` と `pay` のサブコマンドを提供し、共有DBを通じてクロスサーバーで動作する。
 * Paper 側の `/kerria` とラベルを分けるのは、プロキシに同名のコマンドがあると
 * プロキシがコマンドを先に処理し、Paper 側の `/kerria` が実行できなくなるため。
 *
 * `pay` は Paper の `/pay` と同じ `kerria.pay` パーミッションを要求する。
 * `balance` はパーミッションを確認しない。
 */
class VKerriaCommand(
    private val proxy: ProxyServer,
    private val economy: CrossServerEconomy,
    private val currencyId: Int,
) : SimpleCommand {
    override fun execute(invocation: SimpleCommand.Invocation) {
        val source = invocation.source()
        val args = invocation.arguments()
        when (args.getOrNull(0)?.lowercase()) {
            "balance" -> handleBalance(source)
            "pay" -> handlePay(source, args)
            else -> source.sendMessage(text("Usage: /$LABEL <balance|pay>", NamedTextColor.GRAY))
        }
    }

    private fun handleBalance(source: com.velocitypowered.api.command.CommandSource) {
        if (source !is Player) {
            source.sendMessage(text("This command can only be used by players.", NamedTextColor.RED))
            return
        }
        val balance = economy.balanceOf(source.uniqueId, currencyId) ?: BigDecimal.ZERO
        source.sendMessage(text("Your balance: ${format(balance)}", NamedTextColor.GREEN))
    }

    private fun handlePay(
        source: com.velocitypowered.api.command.CommandSource,
        args: Array<String>,
    ) {
        if (source !is Player) {
            source.sendMessage(text("This command can only be used by players.", NamedTextColor.RED))
            return
        }
        if (!source.hasPermission(PAY_PERMISSION)) {
            source.sendMessage(text("You do not have permission to use this command.", NamedTextColor.RED))
            return
        }
        val targetName = args.getOrNull(1)
        val amount = args.getOrNull(2)?.toBigDecimalOrNull()
        if (targetName == null || amount == null) {
            source.sendMessage(text("Usage: /$LABEL pay <player> <amount>", NamedTextColor.GRAY))
            return
        }
        if (amount <= BigDecimal.ZERO) {
            source.sendMessage(text("The amount must be a positive number.", NamedTextColor.RED))
            return
        }

        val target = resolveTarget(targetName)
        if (target == null) {
            source.sendMessage(text("Player $targetName was not found.", NamedTextColor.RED))
            return
        }
        val targetUuid = target.uuid
        if (targetUuid == source.uniqueId) {
            source.sendMessage(text("You cannot send money to yourself.", NamedTextColor.RED))
            return
        }

        when (val result = economy.transfer(source.uniqueId, targetUuid, amount, currencyId)) {
            is CrossServerEconomy.TransferResult.Success -> {
                val formatted = format(amount)
                source.sendMessage(text("Sent $formatted to ${target.displayName}.", NamedTextColor.GREEN))
                // 送金先がプロキシ上にオンラインなら通知する
                proxy.getPlayer(targetUuid).ifPresent { online ->
                    online.sendMessage(text("Received $formatted from ${source.username}.", NamedTextColor.GREEN))
                }
            }
            is CrossServerEconomy.TransferResult.InsufficientFunds ->
                source.sendMessage(text("You do not have enough funds.", NamedTextColor.RED))
            is CrossServerEconomy.TransferResult.AccountNotFound ->
                source.sendMessage(text("Account not found.", NamedTextColor.RED))
            is CrossServerEconomy.TransferResult.Error ->
                source.sendMessage(text("Payment failed: ${result.message}", NamedTextColor.RED))
        }
    }

    /** 送金先として解決したプレイヤー */
    private data class PayTarget(
        val uuid: UUID,
        val displayName: String,
    )

    /**
     * 送金先のプレイヤーを解決する
     *
     * プロキシにオンラインのプレイヤーは現在の UUID でアカウントを引く。
     * 保存されたアカウント名は改名後も更新されないため、名前だけで引くと
     * 同じ名前を以前使っていた別プレイヤーのアカウントを選ぶおそれがある。
     * オフラインのプレイヤーに限り、保存されたアカウント名で検索する
     * （名前が曖昧な場合は null が返り、見つからない扱いになる）。
     */
    private fun resolveTarget(name: String): PayTarget? {
        val online = proxy.getPlayer(name).orElse(null)
        return if (online != null) {
            economy.accountOf(online.uniqueId)?.let { PayTarget(online.uniqueId, online.username) }
        } else {
            economy.resolveAccountByName(name)?.let { account ->
                account.playerUniqueId?.let { PayTarget(it, account.name ?: name) }
            }
        }
    }

    /** 金額を通貨フォーマットで文字列化する（通貨情報が無ければ素の数値） */
    private fun format(amount: BigDecimal): String = economy.currency(currencyId)?.format(amount) ?: amount.toPlainString()

    private fun text(
        content: String,
        color: NamedTextColor,
    ): Component = Component.text(content, color)

    companion object {
        /** プロキシに登録するコマンドのラベル */
        const val LABEL = "vkerria"

        /** `/vkerria pay` に必要なパーミッション（Paper の `/pay` と同じノード） */
        const val PAY_PERMISSION = "kerria.pay"
    }
}
