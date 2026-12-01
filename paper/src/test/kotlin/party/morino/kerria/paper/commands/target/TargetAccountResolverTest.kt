package party.morino.kerria.paper.commands.target

import io.mockk.every
import io.mockk.mockk
import io.papermc.paper.command.brigadier.CommandSourceStack
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import kotlin.test.assertSame

/**
 * [TargetAccountResolver] のセレクタ基準の選び方を確認するテスト
 */
@Suppress("UnstableApiUsage")
class TargetAccountResolverTest {
    @Test
    @DisplayName("Selectors are based on the executor set by /execute")
    fun usesExecutorWhenPresent() {
        val sender = mockk<CommandSender>()
        val executor = mockk<Player>()
        val stack = mockk<CommandSourceStack>()
        every { stack.sender } returns sender
        every { stack.executor } returns executor

        assertSame(executor, TargetAccountResolver.selectorBase(stack))
    }

    @Test
    @DisplayName("Selectors fall back to the sender when there is no executor")
    fun fallsBackToSender() {
        val sender = mockk<CommandSender>()
        val stack = mockk<CommandSourceStack>()
        every { stack.sender } returns sender
        every { stack.executor } returns null

        assertSame(sender, TargetAccountResolver.selectorBase(stack))
    }
}
