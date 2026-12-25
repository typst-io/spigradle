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

package io.typst.minecraftmcp.fabric;

import com.google.gson.JsonObject;
import io.typst.minecraftmcp.bridge.Params;
import io.typst.minecraftmcp.bridge.RpcException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.util.StringUtil;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/**
 * Reads the open screen and acts on it.
 */
final class Screens {
    // the server answers in the next tick, but not to a click that did what the client has expected
    private static final int MAX_SETTLE_TICKS = 5;
    // a plugin often opens the next menu one tick after its answer
    private static final int QUIET_TICKS = 2;

    private Screens() {
    }

    private record Gui(boolean open, String type, String title, JsonObject cursor, List<JsonObject> slots,
                       List<WidgetInfo> widgets, List<String> lines) {
    }

    private record WidgetInfo(int index, String type, String text, boolean active, Object value) {
    }

    /**
     * A widget with the containers it's in, from the screen to the innermost one.
     */
    private record Widget(AbstractWidget widget, List<ContainerEventHandler> parents) {
        String text() {
            return Texts.plain(widget.getMessage());
        }
    }

    static Object read(Params params) throws Exception {
        return GameThread.call(Screens::describe);
    }

    static Object act(Params params) throws Exception {
        boolean waits = params.getBoolean("waits", true);
        Gui shown = GameThread.call(() -> {
            Screen screen = Compat.screen();
            if (screen == null) {
                throw new RpcException("No screen is open");
            }
            act(screen, params);
            return waits ? describe() : null;
        });
        return waits ? awaitAnswer(shown) : Map.of();
    }

    /**
     * Waits until the server has changed what the screen shows, and it stays the same.
     */
    private static Gui awaitAnswer(Gui shown) throws Exception {
        Gui last = shown;
        boolean isAnswered = false;
        for (int ticks = 0, quietTicks = 0; ticks < MAX_SETTLE_TICKS && quietTicks < QUIET_TICKS; ticks++) {
            GameThread.awaitTicks(1);
            Gui gui = GameThread.call(Screens::describe);
            if (!gui.equals(last)) {
                last = gui;
                isAnswered = true;
                quietTicks = 0;
            } else if (isAnswered) {
                quietTicks++;
            }
        }
        return last;
    }

    private static Gui describe() {
        Screen screen = Compat.screen();
        if (screen == null) {
            return new Gui(false, null, null, null, null, null, null);
        }
        JsonObject cursor = null;
        List<JsonObject> slots = null;
        if (screen instanceof AbstractContainerScreen<?> container) {
            ItemStack carried = container.getMenu().getCarried();
            cursor = carried.isEmpty() ? null : Texts.addItem(new JsonObject(), carried);
            slots = readSlots(container.getMenu().slots);
        }
        List<Widget> widgets = findWidgets(screen);
        return new Gui(true, screen.getClass().getSimpleName(), Texts.plain(screen.getTitle()), cursor, slots,
                IntStream.range(0, widgets.size()).mapToObj(i -> describe(i, widgets.get(i))).toList(),
                screen instanceof AbstractSignEditScreen sign ? List.of(sign.messages) : null);
    }

    private static List<JsonObject> readSlots(List<Slot> slots) {
        List<JsonObject> result = new ArrayList<>();
        for (int i = 0; i < slots.size(); i++) {
            Slot slot = slots.get(i);
            if (slot.hasItem()) {
                JsonObject json = new JsonObject();
                json.addProperty("slot", i);
                json.addProperty("inventory", slot.container instanceof Inventory);
                result.add(Texts.addItem(json, slot.getItem()));
            }
        }
        return result;
    }

    private static List<Widget> findWidgets(Screen screen) {
        List<Widget> result = new ArrayList<>();
        collectWidgets(screen, List.of(), result);
        return result;
    }

    private static void collectWidgets(ContainerEventHandler container, List<ContainerEventHandler> parents,
                                       List<Widget> result) {
        List<ContainerEventHandler> path = new ArrayList<>(parents);
        path.add(container);
        for (GuiEventListener child : container.children()) {
            if (child instanceof AbstractWidget widget && !widget.visible) {
                continue;
            }
            if (child instanceof ContainerEventHandler inner) {
                collectWidgets(inner, path, result);
            } else if (child instanceof AbstractWidget widget) {
                result.add(new Widget(widget, path));
            }
        }
    }

    private static WidgetInfo describe(int index, Widget found) {
        AbstractWidget widget = found.widget();
        String type = switch (widget) {
            case EditBox _, MultiLineEditBox _ -> "text_field";
            case Checkbox _ -> "checkbox";
            case AbstractSliderButton _ -> "slider";
            case AbstractButton _ -> "button";
            default -> "text";
        };
        Object value = switch (widget) {
            case EditBox field -> field.getValue();
            case MultiLineEditBox field -> field.getValue();
            case Checkbox checkbox -> checkbox.selected();
            default -> null;
        };
        return new WidgetInfo(index, type, found.text(), widget.active, value);
    }

    private static void act(Screen screen, Params params) throws RpcException {
        String action = params.getString("action");
        switch (action) {
            case "click" -> clickSlot(screen, params, 0, ContainerInput.PICKUP);
            case "right_click" -> clickSlot(screen, params, 1, ContainerInput.PICKUP);
            case "shift_click" -> clickSlot(screen, params, 0, ContainerInput.QUICK_MOVE);
            case "drop" -> clickSlot(screen, params, 0, ContainerInput.THROW);
            case "swap" -> {
                int hotbar = params.getInt("hotbar");
                if ((hotbar < 0 || hotbar > 8) && hotbar != Inventory.SLOT_OFFHAND) {
                    throw new RpcException("hotbar has to be 0-8, or 40 for the off hand");
                }
                clickSlot(screen, params, hotbar, ContainerInput.SWAP);
            }
            case "click_widget" -> clickWidget(findWidget(screen, params.getString("widget")));
            case "type" -> type(screen, params);
            case "close" -> close(screen);
            default -> throw new RpcException("Unknown action: " + action);
        }
    }

    private static void clickSlot(Screen screen, Params params, int button, ContainerInput input) throws RpcException {
        if (!(screen instanceof AbstractContainerScreen<?> container)) {
            throw new RpcException(screen.getClass().getSimpleName() + " has no slots");
        }
        List<Slot> slots = container.getMenu().slots;
        int slot = params.getInt("slot");
        if (slot < 0 || slot >= slots.size()) {
            throw new RpcException("The slots of the menu are 0-" + (slots.size() - 1));
        }
        container.slotClicked(slots.get(slot), slot, button, input);
    }

    /**
     * Finds a widget by its text, or by its index.
     */
    private static Widget findWidget(Screen screen, String key) throws RpcException {
        List<Widget> widgets = findWidgets(screen);
        for (Widget widget : widgets) {
            if (widget.text().equalsIgnoreCase(key)) {
                return widget;
            }
        }
        if (key.matches("\\d{1,4}") && Integer.parseInt(key) < widgets.size()) {
            return widgets.get(Integer.parseInt(key));
        }
        throw new RpcException("No widget '" + key + "', there are: " + widgets.stream().map(Widget::text).toList());
    }

    /**
     * Clicks like the mouse does, also a widget that's scrolled out of view.
     */
    private static void clickWidget(Widget found) throws RpcException {
        AbstractWidget widget = found.widget();
        MouseButtonEvent event = new MouseButtonEvent(
                widget.getX() + widget.getWidth() / 2.0,
                widget.getY() + widget.getHeight() / 2.0,
                new MouseButtonInfo(Compat.leftMouseButton(), 0)
        );
        if (!widget.mouseClicked(event, false)) {
            throw new RpcException("'" + found.text() + "' can't be clicked" + (widget.active ? "" : ", it isn't active"));
        }
        GuiEventListener focused = widget;
        for (ContainerEventHandler parent : found.parents().reversed()) {
            if (focused.shouldTakeFocusAfterInteraction()) {
                parent.setFocused(focused);
            }
            focused = parent;
        }
        widget.mouseReleased(event);
    }

    private static void type(Screen screen, Params params) throws RpcException {
        String text = params.getString("text");
        if (screen instanceof AbstractSignEditScreen sign) {
            writeSign(sign, StringUtil.filterText(text, true).split("\n", -1));
            return;
        }
        AbstractWidget widget = params.has("widget")
                ? findWidget(screen, params.getString("widget")).widget()
                : findWidgets(screen).stream().map(Widget::widget)
                .filter(it -> it instanceof EditBox || it instanceof MultiLineEditBox)
                .findFirst().orElse(null);
        switch (widget) {
            case EditBox field -> {
                if (!field.isEditable()) {
                    throw new RpcException("The text field can't be edited now");
                }
                field.setValue(StringUtil.filterText(text));
                // the screen is told the text before it's cut, and an anvil ignores it if it's too long
                field.setValue(field.getValue());
            }
            case MultiLineEditBox field -> field.setValue(StringUtil.filterText(text, true));
            case null -> throw new RpcException(screen.getClass().getSimpleName() + " has no text field");
            default -> throw new RpcException("The widget isn't a text field");
        }
    }

    private static void writeSign(AbstractSignEditScreen screen, String[] lines) throws RpcException {
        if (lines.length > screen.messages.length) {
            throw new RpcException("A sign has only " + screen.messages.length + " lines");
        }
        for (String line : lines) {
            if (Minecraft.getInstance().font.width(line) > screen.sign.getMaxTextLineWidth()) {
                throw new RpcException("'" + line + "' is too wide for a line of the sign");
            }
        }
        for (int i = 0; i < screen.messages.length; i++) {
            screen.line = i;
            screen.setMessage(i < lines.length ? lines[i] : "");
        }
    }

    private static void close(Screen screen) throws RpcException {
        if (screen instanceof DeathScreen) {
            McpClient.player().respawn();
        } else if (screen.shouldCloseOnEsc() || screen instanceof DisconnectedScreen) {
            screen.onClose();
        } else {
            throw new RpcException(screen.getClass().getSimpleName() + " can't be closed, click one of its buttons");
        }
    }
}
