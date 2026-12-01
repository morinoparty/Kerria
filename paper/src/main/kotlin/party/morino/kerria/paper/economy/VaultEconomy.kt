package party.morino.kerria.paper.economy

import arrow.core.flatMap
import net.milkbowl.vault.economy.AbstractEconomy
import net.milkbowl.vault.economy.EconomyResponse
import org.bukkit.Bukkit
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import party.morino.kerria.api.account.AccountManager
import party.morino.kerria.api.account.BankManager
import party.morino.kerria.api.currency.CurrencyManager
import party.morino.kerria.api.economy.EconomyManager
import party.morino.kerria.api.economy.TransactionContext
import party.morino.kerria.api.files.ConfigManager
import party.morino.kerria.common.economy.AmountScale
import party.morino.kerria.paper.Kerria
import party.morino.kerria.paper.message.TransactionMessageFormatter
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Vault Economy API のブリッジ実装
 *
 * EconomyManager に委譲して Vault API を実現する。
 *
 * Vault から渡される double の金額は [BigDecimal.valueOf] で変換し、EconomyManager 側で
 * DB の小数桁数（4 桁）に切り捨てる。Vault へ返す残高は通貨の小数桁数で切り捨て、
 * 実際の残高より多く見えないようにする。
 */
@Suppress("deprecation")
class VaultEconomy :
    AbstractEconomy(),
    KoinComponent {
    private val plugin: Kerria by inject()
    private val accountManager: AccountManager by inject()
    private val economyManager: EconomyManager by inject()
    private val currencyManager: CurrencyManager by inject()
    private val configManager: ConfigManager by inject()
    private val bankManager: BankManager by inject()

    /** デフォルト通貨IDを取得するヘルパー */
    private val defaultCurrencyId: Int
        get() = configManager.getConfig().economy.defaultCurrencyId

    override fun isEnabled(): Boolean = plugin.isEnabled

    override fun getName(): String = plugin.pluginMeta.name

    override fun hasBankSupport(): Boolean = true

    // 通貨の情報はDBで管理しているため、デフォルト通貨から取得する（取得できなければ一般的な2桁とする）
    override fun fractionalDigits(): Int = currencyManager.getDefaultCurrency().getOrNull()?.fractionalDigits ?: FALLBACK_FRACTIONAL_DIGITS

    override fun format(amount: Double): String {
        // NaN・無限大は BigDecimal に変換できないため、そのまま文字列化する
        if (!amount.isFinite()) return amount.toString()
        val currency =
            currencyManager.getDefaultCurrency().getOrNull()
                ?: return BigDecimal.valueOf(amount).setScale(fractionalDigits(), RoundingMode.HALF_UP).toPlainString()
        return currency.format(BigDecimal.valueOf(amount))
    }

    // 通貨名もDBのデフォルト通貨から取得する（取得できなければ空文字）
    override fun currencyNamePlural(): String = currencyManager.getDefaultCurrency().getOrNull()?.plural ?: ""

    override fun currencyNameSingular(): String = currencyManager.getDefaultCurrency().getOrNull()?.name ?: ""

    // --- アカウント存在確認 ---

    override fun hasAccount(playerName: String): Boolean {
        val player = Bukkit.getOfflinePlayerIfCached(playerName) ?: return false
        return accountManager.getAccount(player.uniqueId).isRight()
    }

    override fun hasAccount(
        playerName: String,
        worldName: String?,
    ): Boolean = hasAccount(playerName)

    // AbstractEconomy の既定実装は名前経由で解決するため、UUID で直接判定する
    override fun hasAccount(player: org.bukkit.OfflinePlayer): Boolean = accountManager.getAccount(player.uniqueId).isRight()

    override fun hasAccount(
        player: org.bukkit.OfflinePlayer,
        worldName: String?,
    ): Boolean = hasAccount(player)

    // --- 残高取得 ---

    override fun getBalance(playerName: String): Double {
        val player = Bukkit.getOfflinePlayerIfCached(playerName) ?: return 0.0
        return getBalanceByUuid(player.uniqueId)
    }

    override fun getBalance(
        playerName: String,
        world: String,
    ): Double = getBalance(playerName)

    override fun getBalance(player: org.bukkit.OfflinePlayer): Double = getBalanceByUuid(player.uniqueId)

    override fun getBalance(
        player: org.bukkit.OfflinePlayer,
        world: String?,
    ): Double = getBalance(player)

    // --- 残高チェック ---

    override fun has(
        playerName: String,
        amount: Double,
    ): Boolean {
        val player = Bukkit.getOfflinePlayerIfCached(playerName) ?: return false
        return hasByUuid(player.uniqueId, amount)
    }

    override fun has(
        playerName: String,
        worldName: String?,
        amount: Double,
    ): Boolean = has(playerName, amount)

    // AbstractEconomy の既定実装は名前経由で解決するため、UUID で直接判定する
    override fun has(
        player: org.bukkit.OfflinePlayer,
        amount: Double,
    ): Boolean = hasByUuid(player.uniqueId, amount)

    override fun has(
        player: org.bukkit.OfflinePlayer,
        worldName: String?,
        amount: Double,
    ): Boolean = has(player, amount)

    // --- 出金 ---

    override fun withdrawPlayer(
        playerName: String?,
        amount: Double,
    ): EconomyResponse {
        if (playerName == null) {
            return EconomyResponse(0.0, 0.0, EconomyResponse.ResponseType.FAILURE, "Player name is null")
        }
        val player =
            Bukkit.getOfflinePlayerIfCached(playerName)
                ?: return EconomyResponse(0.0, 0.0, EconomyResponse.ResponseType.FAILURE, "Player not found")
        return withdrawByUuid(player.uniqueId, amount)
    }

    override fun withdrawPlayer(
        playerName: String?,
        worldName: String?,
        amount: Double,
    ): EconomyResponse = withdrawPlayer(playerName, amount)

    override fun withdrawPlayer(
        player: org.bukkit.OfflinePlayer,
        amount: Double,
    ): EconomyResponse = withdrawByUuid(player.uniqueId, amount)

    override fun withdrawPlayer(
        player: org.bukkit.OfflinePlayer,
        worldName: String?,
        amount: Double,
    ): EconomyResponse = withdrawPlayer(player, amount)

    // --- 入金 ---

    override fun depositPlayer(
        playerName: String?,
        amount: Double,
    ): EconomyResponse {
        if (playerName == null) {
            return EconomyResponse(0.0, 0.0, EconomyResponse.ResponseType.FAILURE, "Player name is null")
        }
        val player =
            Bukkit.getOfflinePlayerIfCached(playerName)
                ?: return EconomyResponse(0.0, 0.0, EconomyResponse.ResponseType.FAILURE, "Player not found")
        return depositByUuid(player.uniqueId, amount)
    }

    override fun depositPlayer(
        playerName: String?,
        worldName: String?,
        amount: Double,
    ): EconomyResponse = depositPlayer(playerName, amount)

    override fun depositPlayer(
        player: org.bukkit.OfflinePlayer,
        amount: Double,
    ): EconomyResponse = depositByUuid(player.uniqueId, amount)

    override fun depositPlayer(
        player: org.bukkit.OfflinePlayer,
        worldName: String?,
        amount: Double,
    ): EconomyResponse = depositPlayer(player, amount)

    // --- アカウント作成 ---

    override fun createPlayerAccount(playerName: String): Boolean {
        val player = Bukkit.getOfflinePlayerIfCached(playerName) ?: return false
        return ensureAccount(player.uniqueId, playerName)
    }

    override fun createPlayerAccount(
        playerName: String,
        worldName: String?,
    ): Boolean = createPlayerAccount(playerName)

    override fun createPlayerAccount(player: org.bukkit.OfflinePlayer): Boolean {
        val name = player.name ?: return false
        return ensureAccount(player.uniqueId, name)
    }

    override fun createPlayerAccount(
        player: org.bukkit.OfflinePlayer,
        worldName: String?,
    ): Boolean = createPlayerAccount(player)

    // --- 銀行機能 ---
    // BankManager に委譲する。残高操作はデフォルト通貨に対して行われる。

    override fun createBank(
        name: String?,
        player: String?,
    ): EconomyResponse {
        if (name == null || player == null) {
            return failure("Bank name or owner is null")
        }
        val owner =
            Bukkit.getOfflinePlayerIfCached(player)
                ?: return failure("Owner not found")
        return createBankByUuid(name, owner.uniqueId)
    }

    override fun createBank(
        name: String,
        player: org.bukkit.OfflinePlayer,
    ): EconomyResponse = createBankByUuid(name, player.uniqueId)

    override fun deleteBank(name: String): EconomyResponse =
        bankManager.deleteBank(name).fold(
            ifLeft = { failure(it.message) },
            ifRight = { success(0.0, 0.0) },
        )

    override fun bankBalance(name: String): EconomyResponse =
        bankManager.bankBalance(name, defaultCurrencyId).fold(
            ifLeft = { failure(it.message) },
            ifRight = { balance -> success(0.0, scaled(balance)) },
        )

    override fun bankHas(
        name: String,
        amount: Double,
    ): EconomyResponse {
        if (!amount.isFinite()) return failure(INVALID_AMOUNT_MESSAGE)
        return bankManager.bankBalance(name, defaultCurrencyId).fold(
            ifLeft = { failure(it.message) },
            ifRight = { balance ->
                val current = scaled(balance)
                // 表示用に丸めた残高ではなく、実際の残高と出金時と同じ切り捨て後の金額で比較する
                if (balance >= AmountScale.normalize(BigDecimal.valueOf(amount))) {
                    success(amount, current)
                } else {
                    EconomyResponse(amount, current, EconomyResponse.ResponseType.FAILURE, "Insufficient bank funds")
                }
            },
        )
    }

    override fun bankWithdraw(
        name: String,
        amount: Double,
    ): EconomyResponse {
        // NaN・無限大は BigDecimal に変換できないため、例外を投げずに失敗として返す
        if (!amount.isFinite()) return failure(INVALID_AMOUNT_MESSAGE)
        val caller = CallerPluginIdentifier.identify() ?: "Vault"
        val value = BigDecimal.valueOf(amount)
        // TransactionContext のメッセージがあれば取引ログに付けるため、EconomyManager を直接呼ぶ
        // （BankManager の入出金にはメッセージを渡す引数がないため）
        val result =
            contextMessage()?.let { message ->
                bankManager.getBank(name).flatMap { bank ->
                    economyManager.withdraw(bank.accountId, defaultCurrencyId, value, message, caller)
                }
            } ?: bankManager.withdraw(name, defaultCurrencyId, value, caller)
        return result.fold(
            ifLeft = { failure(it.message) },
            ifRight = { newBalance -> success(appliedAmount(amount), scaled(newBalance)) },
        )
    }

    override fun bankDeposit(
        name: String,
        amount: Double,
    ): EconomyResponse {
        // NaN・無限大は BigDecimal に変換できないため、例外を投げずに失敗として返す
        if (!amount.isFinite()) return failure(INVALID_AMOUNT_MESSAGE)
        val caller = CallerPluginIdentifier.identify() ?: "Vault"
        val value = BigDecimal.valueOf(amount)
        // TransactionContext のメッセージがあれば取引ログに付けるため、EconomyManager を直接呼ぶ
        // （BankManager の入出金にはメッセージを渡す引数がないため）
        val result =
            contextMessage()?.let { message ->
                bankManager.getBank(name).flatMap { bank ->
                    economyManager.deposit(bank.accountId, defaultCurrencyId, value, message, caller)
                }
            } ?: bankManager.deposit(name, defaultCurrencyId, value, caller)
        return result.fold(
            ifLeft = { failure(it.message) },
            ifRight = { newBalance -> success(appliedAmount(amount), scaled(newBalance)) },
        )
    }

    override fun isBankOwner(
        name: String,
        playerName: String?,
    ): EconomyResponse {
        if (playerName == null) {
            return failure("Player name is null")
        }
        val player =
            Bukkit.getOfflinePlayerIfCached(playerName)
                ?: return failure("Player not found")
        return isBankOwnerByUuid(name, player.uniqueId)
    }

    override fun isBankOwner(
        name: String,
        player: org.bukkit.OfflinePlayer,
    ): EconomyResponse = isBankOwnerByUuid(name, player.uniqueId)

    override fun isBankMember(
        name: String,
        playerName: String,
    ): EconomyResponse {
        val player =
            Bukkit.getOfflinePlayerIfCached(playerName)
                ?: return failure("Player not found")
        return isBankMemberByUuid(name, player.uniqueId)
    }

    override fun isBankMember(
        name: String,
        player: org.bukkit.OfflinePlayer,
    ): EconomyResponse = isBankMemberByUuid(name, player.uniqueId)

    override fun getBanks(): List<String> = bankManager.listBanks().getOrNull()?.map { it.name } ?: emptyList()

    // --- 内部ヘルパーメソッド ---

    /**
     * アカウントが無い場合だけ作成する
     *
     * 既存アカウントに対して getOrCreateAccount を呼ぶと、Bukkit のキャッシュにある古い名前で
     * アカウント名が上書きされ、現在その名前を使っているプレイヤーから名前を奪ってしまう。
     * 名前の更新は参加時の処理に任せ、ここでは存在確認だけを行う。
     */
    private fun ensureAccount(
        uuid: java.util.UUID,
        name: String,
    ): Boolean =
        accountManager.getAccount(uuid).isRight() ||
            accountManager.getOrCreateAccount(uuid, name).isRight()

    /** 成功レスポンスを生成する */
    private fun success(
        amount: Double,
        balance: Double,
    ): EconomyResponse = EconomyResponse(amount, balance, EconomyResponse.ResponseType.SUCCESS, null)

    /** 失敗レスポンスを生成する */
    private fun failure(message: String?): EconomyResponse = EconomyResponse(0.0, 0.0, EconomyResponse.ResponseType.FAILURE, message)

    /**
     * 残高を通貨の小数桁数で切り捨てて Double に変換する
     *
     * 四捨五入すると実際より多い残高を返し、has() が true でも出金に失敗することがあるため切り捨てる。
     */
    private fun scaled(balance: BigDecimal): Double = balance.setScale(fractionalDigits(), RoundingMode.DOWN).toDouble()

    /** 実際に増減した金額（DB の桁数で切り捨て後）を Double で返す */
    private fun appliedAmount(amount: Double): Double = AmountScale.normalize(BigDecimal.valueOf(amount)).toDouble()

    /** UUID からアカウントの実際の残高（丸める前）を取得する。取得できなければ null */
    private fun rawBalanceByUuid(uuid: java.util.UUID): BigDecimal? {
        val account = accountManager.getAccount(uuid).getOrNull() ?: return null
        return accountManager.getBalance(account.accountId, defaultCurrencyId).getOrNull()
    }

    /**
     * UUID のアカウントが指定額以上を所持しているか判定する
     *
     * 出金時と同じく、金額を DB の桁数で切り捨ててから実際の残高と比較する。
     */
    private fun hasByUuid(
        uuid: java.util.UUID,
        amount: Double,
    ): Boolean {
        if (!amount.isFinite()) return false
        // 残高を取得できない場合は従来どおり 0 として扱う
        val balance = rawBalanceByUuid(uuid) ?: BigDecimal.ZERO
        return balance >= AmountScale.normalize(BigDecimal.valueOf(amount))
    }

    /** UUID を所有者として銀行を作成する */
    private fun createBankByUuid(
        name: String,
        ownerUuid: java.util.UUID,
    ): EconomyResponse =
        bankManager.createBank(name, ownerUuid).fold(
            ifLeft = { failure(it.message) },
            ifRight = { success(0.0, 0.0) },
        )

    /** UUID が銀行の所有者か判定する */
    private fun isBankOwnerByUuid(
        name: String,
        uuid: java.util.UUID,
    ): EconomyResponse =
        bankManager.isOwner(name, uuid).fold(
            ifLeft = { failure(it.message) },
            ifRight = { owner ->
                if (owner) success(0.0, 0.0) else failure("Not the bank owner")
            },
        )

    /** UUID が銀行のメンバーか判定する */
    private fun isBankMemberByUuid(
        name: String,
        uuid: java.util.UUID,
    ): EconomyResponse =
        bankManager.isMember(name, uuid).fold(
            ifLeft = { failure(it.message) },
            ifRight = { member ->
                if (member) success(0.0, 0.0) else failure("Not a bank member")
            },
        )

    /** UUID からアカウントの残高を取得する */
    private fun getBalanceByUuid(uuid: java.util.UUID): Double = rawBalanceByUuid(uuid)?.let { scaled(it) } ?: 0.0

    /** UUID から出金する */
    private fun withdrawByUuid(
        uuid: java.util.UUID,
        amount: Double,
    ): EconomyResponse {
        // NaN・無限大は BigDecimal に変換できないため、例外を投げずに失敗として返す
        if (!amount.isFinite()) return failure(INVALID_AMOUNT_MESSAGE)
        val account =
            accountManager.getAccount(uuid).getOrNull()
                ?: return EconomyResponse(0.0, 0.0, EconomyResponse.ResponseType.FAILURE, "Account not found")

        // 呼び出し元プラグインを自動検出（特定できない場合は "Vault" をフォールバック）
        val callerPlugin = CallerPluginIdentifier.identify() ?: "Vault"

        return economyManager
            .withdraw(
                account.accountId,
                defaultCurrencyId,
                BigDecimal.valueOf(amount),
                // アドオンなどが TransactionContext に設定したメッセージがあれば取引ログに付ける
                message = contextMessage(),
                treatePluginName = callerPlugin,
            ).fold(
                ifLeft = { error ->
                    val balance = getBalanceByUuid(uuid)
                    EconomyResponse(amount, balance, EconomyResponse.ResponseType.FAILURE, error.message)
                },
                ifRight = { newBalance ->
                    EconomyResponse(
                        appliedAmount(amount),
                        scaled(newBalance),
                        EconomyResponse.ResponseType.SUCCESS,
                        null,
                    )
                },
            )
    }

    /** UUID から入金する */
    private fun depositByUuid(
        uuid: java.util.UUID,
        amount: Double,
    ): EconomyResponse {
        // NaN・無限大は BigDecimal に変換できないため、例外を投げずに失敗として返す
        if (!amount.isFinite()) return failure(INVALID_AMOUNT_MESSAGE)
        val account =
            accountManager.getAccount(uuid).getOrNull()
                ?: return EconomyResponse(0.0, 0.0, EconomyResponse.ResponseType.FAILURE, "Account not found")

        // 呼び出し元プラグインを自動検出（特定できない場合は "Vault" をフォールバック）
        val callerPlugin = CallerPluginIdentifier.identify() ?: "Vault"

        return economyManager
            .deposit(
                account.accountId,
                defaultCurrencyId,
                BigDecimal.valueOf(amount),
                // アドオンなどが TransactionContext に設定したメッセージがあれば取引ログに付ける
                message = contextMessage(),
                treatePluginName = callerPlugin,
            ).fold(
                ifLeft = { error ->
                    val balance = getBalanceByUuid(uuid)
                    EconomyResponse(amount, balance, EconomyResponse.ResponseType.FAILURE, error.message)
                },
                ifRight = { newBalance ->
                    EconomyResponse(
                        appliedAmount(amount),
                        scaled(newBalance),
                        EconomyResponse.ResponseType.SUCCESS,
                        null,
                    )
                },
            )
    }

    /**
     * 現在のスレッドの [TransactionContext] に設定されたメッセージを、取引ログの保存形式に変換する
     *
     * 他のプラグインが設定したメッセージのため、プレーンテキストとして扱い（タグはエスケープ）、
     * 取引ログのカラムに収まらない長さは切り詰める。
     *
     * @return 保存形式のメッセージ。未設定・空の場合は null
     */
    private fun contextMessage(): String? {
        val raw = TransactionContext.currentMessage()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val stored = TransactionMessageFormatter.fromPlainText(raw)
        if (TransactionMessageFormatter.isValid(stored)) return stored
        // エスケープで文字数が最大 2 倍になるため、半分に切り詰めてから変換する
        return TransactionMessageFormatter.fromPlainText(raw.take(TransactionMessageFormatter.MAX_LENGTH / 2 - 1) + "…")
    }

    private companion object {
        // デフォルト通貨を取得できない場合に使う小数点以下の桁数
        const val FALLBACK_FRACTIONAL_DIGITS = 2

        // 有限でない金額（NaN・無限大）を渡されたときの失敗メッセージ
        const val INVALID_AMOUNT_MESSAGE = "Invalid amount"
    }
}
