package party.morino.kerria.velocity

import com.google.inject.Inject
import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent
import com.velocitypowered.api.plugin.annotation.DataDirectory
import com.velocitypowered.api.proxy.ProxyServer
import com.zaxxer.hikari.HikariDataSource
import io.github.miniplaceholders.api.Expansion
import org.slf4j.Logger
import party.morino.kerria.common.database.DatabaseInitializer
import party.morino.kerria.common.placeholder.KerriaPlaceholders
import party.morino.kerria.velocity.command.VKerriaCommand
import party.morino.kerria.velocity.economy.CrossServerEconomy
import party.morino.kerria.velocity.files.VelocityConfigManager
import party.morino.kerria.velocity.placeholder.VelocityPlaceholderBalanceSource
import java.nio.file.Path

/**
 * Kerria の Velocity プロキシプラグイン
 *
 * Paper 側と同じ共有データベース（PostgreSQL 推奨）へ接続し、
 * プロキシ上でクロスサーバーの残高照会・送金コマンドを提供する。
 */
class KerriaVelocity
    @Inject
    constructor(
        private val proxy: ProxyServer,
        private val logger: Logger,
        @DataDirectory private val dataDirectory: Path,
    ) {
        // PostgreSQL 使用時の接続プール（シャットダウン時に閉じる）
        private var dataSource: HikariDataSource? = null

        // 登録した MiniPlaceholders のエクスパンション（MiniPlaceholders が無い環境で API クラスを読み込まないよう Any で保持する）
        private var expansion: Any? = null

        @Subscribe
        fun onProxyInitialize(event: ProxyInitializeEvent) {
            // 設定を読み込み、共有データベースへ接続する
            val config = VelocityConfigManager.load(dataDirectory, logger)
            // 接続失敗（PostgreSQL に繋がらない・モード不正）やスキーマ作成失敗は例外になるため、ここで捕捉して無効化する
            val result =
                try {
                    DatabaseInitializer.connect(config.database, dataDirectory.toFile()) { logger.info(it) }
                } catch (e: Exception) {
                    logger.error("Failed to connect to the database. Cross-server economy is disabled.", e)
                    return
                }
            if (!result.success) {
                logger.error("Failed to connect to the database. Cross-server economy is disabled.")
                return
            }
            dataSource = result.dataSource
            // スキーマを作成（既に存在すれば差分のみ）
            try {
                DatabaseInitializer.createTables(warn = { logger.warn(it) })
            } catch (e: Exception) {
                logger.error("Failed to create database tables. Cross-server economy is disabled.", e)
                closeDataSource()
                return
            }

            // コマンドを登録する
            val economy = CrossServerEconomy(config.defaultCurrencyId)
            val meta =
                proxy.commandManager
                    .metaBuilder(VKerriaCommand.LABEL)
                    .plugin(this)
                    .build()
            proxy.commandManager.register(meta, VKerriaCommand(proxy, economy, config.defaultCurrencyId))

            // MiniPlaceholders 連携の登録（存在する場合のみ）
            registerPlaceholders(economy, config.defaultCurrencyId)

            logger.info("Kerria (Velocity) has been enabled.")
        }

        /**
         * MiniPlaceholders が存在する場合に Kerria のプレースホルダーを登録する
         *
         * プロキシ上のプラグイン（タブリストなど）から、共有データベースの残高を表示できるようにする。
         */
        private fun registerPlaceholders(
            economy: CrossServerEconomy,
            defaultCurrencyId: Int,
        ) {
            // MiniPlaceholders が無い環境では API のクラスを読み込まないよう、参照はこのガードの内側に閉じ込める
            if (!proxy.pluginManager.isLoaded(MINI_PLACEHOLDERS_ID)) {
                return
            }
            try {
                val version =
                    proxy.pluginManager
                        .ensurePluginContainer(this)
                        .description.version
                        .orElse("unknown")
                expansion =
                    KerriaPlaceholders
                        .create(VelocityPlaceholderBalanceSource(economy, defaultCurrencyId), version)
                        .also { it.register() }
                logger.info("Registered MiniPlaceholders expansion.")
            } catch (e: Exception) {
                // 連携の失敗は致命的ではないため、警告のみで続行する
                logger.warn("Failed to register MiniPlaceholders expansion: ${e.message}")
            }
        }

        /**
         * プロキシ停止時にエクスパンションの登録を解除し、接続プールを閉じる
         */
        @Subscribe
        fun onProxyShutdown(event: ProxyShutdownEvent) {
            // expansion が null でない場合のみ MiniPlaceholders のクラスに触れる
            expansion?.let { registered ->
                try {
                    (registered as Expansion).unregister()
                } catch (e: Exception) {
                    logger.warn("Failed to unregister MiniPlaceholders expansion: ${e.message}")
                }
            }
            expansion = null
            closeDataSource()
        }

        /**
         * 接続プールを閉じる（SQLite の場合は何もしない）
         */
        private fun closeDataSource() {
            dataSource?.close()
            dataSource = null
        }

        private companion object {
            // MiniPlaceholders の Velocity プラグインID
            const val MINI_PLACEHOLDERS_ID = "miniplaceholders"
        }
    }
