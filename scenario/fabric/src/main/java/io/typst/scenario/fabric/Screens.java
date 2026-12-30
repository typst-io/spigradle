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

package io.typst.scenario.fabric;

import com.google.gson.JsonObject;
import io.typst.scenario.bridge.Params;
import io.typst.scenario.bridge.RpcException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractScrollArea;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import net.minecraft.client.gui.screens.multiplayer.CodeOfConductScreen;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.util.StringUtil;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Reads the open screen, and writes into it. {@link Mouse} and {@link Keys} do the rest.
 */
final class Screens {
    private static final String TEXT = "text";
    private static final String BUTTON = "button";

    private Screens() {
    }

    private record Gui(boolean open, String type, String title, JsonObject carried, List<JsonObject> slots,
                       List<WidgetInfo> widgets) {
    }

    private record WidgetInfo(String type, String text, boolean active, Object value) {
    }

    /**
     * A widget with the containers it's in, from the screen to the innermost one.
     */
    private record Widget(AbstractWidget widget, List<ContainerEventHandler> parents) {
        String text() {
            return Texts.plain(widget.getMessage());
        }

        String type() {
            return switch (widget) {
                case EditBox _, MultiLineEditBox _ -> "text_field";
                case Checkbox _ -> "checkbox";
                case AbstractSliderButton _ -> "slider";
                case AbstractButton _ -> BUTTON;
                default -> TEXT;
            };
        }
    }

    static Object read(Params params) throws Exception {
        return GameThread.call(Screens::describe);
    }

    private static Gui describe() {
        Screen screen = Compat.screen();
        if (screen == null) {
            return new Gui(false, null, null, null, null, null);
        }
        JsonObject carried = null;
        List<JsonObject> slots = null;
        if (screen instanceof AbstractContainerScreen<?> container) {
            ItemStack item = container.getMenu().getCarried();
            carried = item.isEmpty() ? null : Texts.addItem(new JsonObject(), item);
            slots = readSlots(container.getMenu().slots);
        }
        return new Gui(true, screen.getClass().getSimpleName(), Texts.plain(screen.getTitle()), carried, slots,
                findWidgets(screen).stream().map(Screens::describe).toList());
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

    /**
     * Whether the server waits until the player has clicked a button there, and does nothing else for the player until then.
     */
    static boolean isQuestion(Screen screen) {
        return screen instanceof ClientCommonPacketListenerImpl.PackConfirmScreen || screen instanceof CodeOfConductScreen;
    }

    static List<String> findButtons(Screen screen) {
        return findWidgets(screen).stream().filter(it -> it.type().equals(BUTTON)).map(Widget::text).toList();
    }

    /**
     * What to do before the player can do something else than to use the screen.
     */
    static String describeWayOut(Screen screen) {
        return isQuestion(screen) ? "Click one of its buttons first: " + findButtons(screen)
                : "Close it first: press(\"" + Keys.ESCAPE + "\")";
    }

    private static WidgetInfo describe(Widget found) {
        Object value = switch (found.widget()) {
            case EditBox field -> field.getValue();
            case MultiLineEditBox field -> field.getValue();
            case Checkbox checkbox -> checkbox.selected();
            default -> null;
        };
        return new WidgetInfo(found.type(), found.text(), found.widget().active, value);
    }

    /**
     * The middle of the button or the text field with the text, which is scrolled into view. A label often has the same
     * text as its field.
     */
    static Mouse.Point findWidget(Screen screen, String text) throws RpcException {
        List<Widget> widgets = findWidgets(screen).stream().filter(it -> !it.type().equals(TEXT)).toList();
        Widget found = widgets.stream().filter(it -> it.text().equalsIgnoreCase(text)).findFirst()
                .or(() -> widgets.stream().filter(it -> it.text().contains(text)).findFirst())
                .orElseThrow(() -> new RpcException(screen.getClass().getSimpleName() + " has no button or text field '" + text
                        + "'" + (widgets.isEmpty() ? "" : ", there are: " + widgets.stream().map(Widget::text).toList())));
        AbstractWidget widget = found.widget();
        for (ContainerEventHandler parent : found.parents()) {
            if (parent instanceof AbstractScrollArea area
                    && (widget.getY() < area.getY() || widget.getBottom() > area.getBottom())) {
                area.setScrollAmount(area.scrollAmount() + widget.getY() + widget.getHeight() / 2.0
                        - area.getY() - area.getHeight() / 2.0);
            }
        }
        return new Mouse.Point(widget.getX() + widget.getWidth() / 2.0, widget.getY() + widget.getHeight() / 2.0);
    }

    /**
     * Replaces the text of the sign, or of the text field with the focus, or of the first one if none has it.
     */
    static Object input(Params params) throws Exception {
        String text = params.getString("text");
        GameThread.call(() -> {
            input(Compat.screen(), text);
            return null;
        });
        return Map.of();
    }

    private static void input(Screen screen, String text) throws RpcException {
        if (screen == null || screen instanceof ChatScreen) {
            throw new RpcException("No text field or sign is open. chat(...) sends messages and commands");
        }
        if (screen instanceof AbstractSignEditScreen sign) {
            writeSign(sign, StringUtil.filterText(text, true).split("\n", -1));
            return;
        }
        AbstractWidget widget = findFocused(screen) instanceof AbstractWidget focused && isTextField(focused) ? focused
                : findWidgets(screen).stream().map(Widget::widget).filter(Screens::isTextField).findFirst().orElse(null);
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
            case null, default -> throw new RpcException(screen.getClass().getSimpleName() + " has no text field");
        }
    }

    private static boolean isTextField(AbstractWidget widget) {
        return widget instanceof EditBox || widget instanceof MultiLineEditBox;
    }

    private static GuiEventListener findFocused(Screen screen) {
        GuiEventListener focused = screen.getFocused();
        while (focused instanceof ContainerEventHandler container && container.getFocused() != null) {
            focused = container.getFocused();
        }
        return focused;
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

    /**
     * Closes the open screen, if there is one. It sends the text of a sign, and respawns a dead player.
     *
     * @param force also a screen that only its buttons close, but not a question of the server
     */
    static void close(boolean force) throws RpcException {
        Screen screen = Compat.screen();
        if (screen == null) {
            return;
        }
        if (screen instanceof DeathScreen) {
            ScenarioMod.player().respawn();
        } else if (screen.shouldCloseOnEsc() || screen instanceof DisconnectedScreen) {
            screen.onClose();
        } else if (force) {
            if (!isQuestion(screen)) {
                Compat.closeScreen();
            }
        } else {
            throw new RpcException(screen.getClass().getSimpleName() + " can't be closed, click one of its buttons");
        }
    }
}
