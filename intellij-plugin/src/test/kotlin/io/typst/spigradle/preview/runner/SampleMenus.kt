/*
 * Copyright (c) 2026 Spigradle contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

@file:Suppress("unused", "UNUSED_PARAMETER")

package io.typst.spigradle.preview.runner

import io.typst.view.ChestView
import java.util.UUID
import java.util.concurrent.CompletableFuture

enum class Tab { SELL, BUY }

data class Offer(val material: String, val price: Long, val seller: UUID)

data class MenuConfig(val title: String = "Shop", val rows: Int = 6, val button: ButtonConfig = ButtonConfig("Next", listOf(1, 2)))

data class ButtonConfig(val label: String, val slots: List<Int>)

data class Range(val min: Int, val max: Int) {
    init {
        require(min < max) { "min must be below max" }
    }
}

sealed interface Target
data class PlayerTarget(val name: String) : Target
data class LandTarget(val land: String) : Target

data class Folder(val name: String, val children: List<Folder>)

interface Wallet {
    fun balance(player: UUID): Long
    val currency: String
}

/** Final, and needs a connection that is not there. */
class Repository(private val url: String) {
    fun offers(): List<Offer> = error("not connected to $url")
}

class Messages(private val config: () -> MenuConfig) {
    fun title(page: Int): String = "${config().title} $page"
}

class ShopMenu(
    private val messages: Messages,
    private val wallet: Wallet,
    private val repository: Repository,
    private val rankOf: (UUID) -> Int? = { null },
    private val vault: Vault? = null,
) {
    private fun vault(): ChestView = ChestView("keys ${requireNotNull(vault).keys}")

    private fun view(tab: Tab, page: Int): ChestView =
        ChestView("${messages.title(page)} $tab ${wallet.balance(UUID(0, 0))} ${wallet.currency} ${rankOf(UUID(0, 0))}")

    private fun offers(): ChestView = ChestView("${repository.offers().size} offers")
}

class Vault(val keys: Int)

class CyclicMenu(private val self: Cyclic) {
    fun view(): ChestView = ChestView("cyclic ${self.next != null}")
}

class Cyclic(val next: Cyclic?)

object Menus {
    fun sized(title: String, size: Int, items: Map<Int, String>, suffix: String = "!", onClick: (Int) -> Unit = {}): ChestView {
        require(size == 27 || size == 54)
        require(items.keys.all { it in 0 until size })
        return ChestView("$title $size ${items.size}$suffix")
    }

    fun nullable(id: String?): ChestView = ChestView("id=$id")
    fun ranged(range: Range): ChestView = ChestView("${range.min < range.max}")
    fun target(target: Target): ChestView = ChestView(target.toString())
    fun offers(offers: List<Offer>): ChestView = ChestView(offers.joinToString { it.material })
    fun tree(folder: Folder): ChestView = ChestView("${folder.children.size}")
    fun future(offers: CompletableFuture<List<Offer>>): ChestView = ChestView("${offers.join().size}")
    fun config(config: MenuConfig): ChestView = ChestView("${config.title}|${config.rows}|${config.button.label}|${config.button.slots}")
    fun overloaded(page: Int): ChestView = ChestView("int")
    fun overloaded(tab: Tab): ChestView = ChestView("tab")
    fun failing(page: Int): ChestView = error("always $page")
    fun two(width: Int, height: Int): ChestView {
        require(width == 9)
        require(height == 6)
        return ChestView("$width x $height")
    }
}

fun String.extended(page: Int = 7): ChestView = ChestView("$this $page")
