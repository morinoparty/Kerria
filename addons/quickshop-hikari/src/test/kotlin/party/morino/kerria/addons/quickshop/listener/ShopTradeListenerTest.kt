package party.morino.kerria.addons.quickshop.listener

import net.kyori.adventure.text.Component
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/**
 * QuickShop の取引内容からログの値を求める処理のテスト
 */
class ShopTradeListenerTest {
    @Test
    @DisplayName("Stacking shop multiplies the trade amount by the stack size")
    fun stackingShopItemCount() {
        assertEquals(128, tradedItemCount(2, 64))
    }

    @Test
    @DisplayName("Non-stacking shop keeps the trade amount as the item count")
    fun nonStackingShopItemCount() {
        assertEquals(16, tradedItemCount(16, 1))
    }

    @Test
    @DisplayName("Custom name takes priority over item name")
    fun customNameFirst() {
        val name = resolveItemName(Component.text("Renamed"), Component.text("Mythril Sword"), "iron_sword")
        assertEquals("Renamed", name)
    }

    @Test
    @DisplayName("Item name is used when there is no custom name")
    fun itemNameFallback() {
        assertEquals("Mythril Sword", resolveItemName(null, Component.text("Mythril Sword"), "iron_sword"))
    }

    @Test
    @DisplayName("Item ID is used when the item has no name")
    fun typeKeyFallback() {
        assertEquals("iron_sword", resolveItemName(null, null, "iron_sword"))
    }
}
