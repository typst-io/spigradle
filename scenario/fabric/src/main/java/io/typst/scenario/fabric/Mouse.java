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

import com.mojang.blaze3d.platform.Window;
import io.typst.scenario.bridge.Params;
import io.typst.scenario.bridge.RpcException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.ActiveTextCollector;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.TextAlignment;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.inventory.Slot;
import org.joml.Matrix3x2f;
import org.joml.Vector2f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The mouse of the player on a screen. It's only where the game believes that the mouse is: the one of the user stays
 * where it is.
 */
final class Mouse {
    // the slot of the game for next to the menu
    private static final int OUTSIDE = -999;
    private static final int MAX_FRAMES = 20;

    // all are only used on the main thread
    // null before the first hover. The game's own position follows the mouse of the user if the window is visible
    private static Point at;
    private static MouseButtonInfo held;
    private static Screen openedChat;

    private Mouse() {
    }

    /**
     * A point of the screen, in the units of the menus.
     */
    record Point(double x, double y) {
    }

    /**
     * Where the text is in the chat.
     *
     * @param isActive whether something happens there, on a click or below the mouse
     */
    private record Found(Point point, boolean isActive) {
    }

    static Object hover(Params params) throws Exception {
        // -1 for a text
        int slot = params.has("slot") ? params.getInt("slot") : -1;
        boolean isDone = GameThread.call(() -> {
            moveTo(slot == -1 ? findText(params.getString("text"), params.getLong("since", 0)) : findSlot(slot));
            return !(Compat.screen() instanceof AbstractContainerScreen<?> screen) || Compat.updateHoveredSlot(screen, at.x(), at.y());
        });
        if (isDone) {
            return Map.of();
        }
        GameThread.awaitFrame();
        // the menu only knows the slot below the mouse after it was drawn, which takes longer while the world loads
        for (int i = 0; slot >= 0 && i < MAX_FRAMES && !GameThread.call(() -> isOver(slot)); i++) {
            GameThread.awaitFrame();
        }
        return Map.of();
    }

    private static boolean isOver(int slot) {
        // another menu may have opened meanwhile
        return !(Compat.screen() instanceof AbstractContainerScreen<?> screen)
                || screen.hoveredSlot != null && screen.getMenu().slots.indexOf(screen.hoveredSlot) == slot;
    }

    private static Point findSlot(int number) throws RpcException {
        if (!(Compat.screen() instanceof AbstractContainerScreen<?> screen)) {
            throw new RpcException(Compat.screen() == null ? "No menu is open"
                    : Compat.screen().getClass().getSimpleName() + " has no slots");
        }
        if (number == OUTSIDE) {
            return new Point(1, 1);
        }
        List<Slot> slots = screen.getMenu().slots;
        if (number < 0 || number >= slots.size()) {
            throw new RpcException("The slots of the menu are 0-" + (slots.size() - 1));
        }
        // the middle of it
        return new Point(screen.leftPos + slots.get(number).x + 8, screen.topPos + slots.get(number).y + 8);
    }

    private static Point findText(String text, long since) throws RpcException {
        Screen screen = Compat.screen();
        if (screen != null && !(screen instanceof ChatScreen)) {
            return Screens.findWidget(screen, text);
        }
        if (!Chat.contains(text, since)) {
            throw new RpcException("No message contains '" + text + "'");
        }
        if (screen == null) {
            openedChat = new ChatScreen("", false);
            Compat.openScreen(openedChat);
        }
        return findInChat(text).orElseThrow(() -> new RpcException("'" + text
                + "' isn't in one line of the chat. Give a shorter part of the message"));
    }

    /**
     * The latest line with the text, if possible one where something happens.
     */
    private static Optional<Point> findInChat(String text) {
        Minecraft client = Minecraft.getInstance();
        List<Found> found = new ArrayList<>();
        ((ChatComponent) Compat.hud("chat")).captureClickableText(new ActiveTextCollector() {
            private Parameters parameters = new Parameters(new Matrix3x2f());

            @Override
            public Parameters defaultParameters() {
                return parameters;
            }

            @Override
            public void defaultParameters(Parameters parameters) {
                this.parameters = parameters;
            }

            @Override
            public void accept(TextAlignment alignment, int x, int y, Parameters parameters, FormattedCharSequence line) {
                findIn(client.font, line, text).forEach(it -> {
                    Vector2f at = parameters.pose().transformPosition((float) (x + it.point().x()), y + 4F, new Vector2f());
                    found.add(new Found(new Point(at.x, at.y), it.isActive()));
                });
            }

            @Override
            public void acceptScrolling(Component text, int center, int left, int right, int top, int bottom, Parameters parameters) {
                // the chat has none
            }
        }, client.getWindow().getGuiScaledHeight(), (int) Compat.hud("tickCount"), ChatComponent.DisplayMode.FOREGROUND);
        return found.stream().max(Comparator.comparing(Found::isActive).thenComparing(it -> it.point().y())).map(Found::point);
    }

    /**
     * The middle of each place that has the text.
     */
    private static List<Found> findIn(Font font, FormattedCharSequence line, String text) {
        StringBuilder plain = new StringBuilder();
        List<Style> styles = new ArrayList<>();
        List<Integer> widths = new ArrayList<>();
        line.accept((position, style, codepoint) -> {
            plain.appendCodePoint(codepoint);
            int width = font.width(FormattedCharSequence.codepoint(codepoint, style));
            for (int i = 0; i < Character.charCount(codepoint); i++) {
                styles.add(style);
                widths.add(i == 0 ? width : 0);
            }
            return true;
        });
        List<Found> found = new ArrayList<>();
        for (int start = plain.indexOf(text); start >= 0; start = plain.indexOf(text, start + 1)) {
            int end = start + text.length();
            double before = widths.subList(0, start).stream().mapToInt(it -> it).sum();
            double width = widths.subList(start, end).stream().mapToInt(it -> it).sum();
            Style style = styles.get((start + end) / 2);
            found.add(new Found(new Point(before + width / 2, 0), style.getClickEvent() != null || style.getHoverEvent() != null));
        }
        return found;
    }

    private static void moveTo(Point point) {
        Screen screen = Compat.screen();
        if (held != null) {
            // the slot where it was pressed belongs to the drag too: a real mouse moves on it first
            screen.mouseDragged(new MouseButtonEvent(at.x(), at.y(), held), 0, 0);
        }
        Point before = at;
        at = point;
        place(point);
        screen.mouseMoved(point.x(), point.y());
        if (held != null) {
            screen.mouseDragged(new MouseButtonEvent(point.x(), point.y(), held), point.x() - before.x(), point.y() - before.y());
        }
    }

    private static void place(Point point) {
        MouseHandler mouse = Minecraft.getInstance().mouseHandler;
        Window window = Minecraft.getInstance().getWindow();
        mouse.xpos = point.x() * window.getScreenWidth() / window.getGuiScaledWidth();
        mouse.ypos = point.y() * window.getScreenHeight() / window.getGuiScaledHeight();
    }

    /**
     * Presses the button on the open screen.
     */
    static void press(int button, int modifiers) throws RpcException {
        Screen screen = Compat.screen();
        if (at == null) {
            throw new RpcException("The mouse isn't on anything yet. Call hover first");
        }
        if (screen instanceof ChatScreen) {
            requireInGame(at);
        }
        release();
        held = new MouseButtonInfo(button, modifiers);
        // never a double click: it would depend on how fast the scenario is
        screen.mouseClicked(new MouseButtonEvent(at.x(), at.y(), held), false);
    }

    static void release() {
        if (held == null) {
            return;
        }
        Screen screen = Compat.screen();
        MouseButtonEvent event = new MouseButtonEvent(at.x(), at.y(), held);
        held = null;
        if (screen != null) {
            screen.mouseReleased(event);
        }
        closeChat();
    }

    /**
     * What leaves the game isn't clicked: links, files and the clipboard of the user.
     */
    private static void requireInGame(Point point) throws RpcException {
        Minecraft client = Minecraft.getInstance();
        ActiveTextCollector.ClickableStyleFinder finder =
                new ActiveTextCollector.ClickableStyleFinder(client.font, (int) point.x(), (int) point.y());
        ((ChatComponent) Compat.hud("chat")).captureClickableText(finder, client.getWindow().getGuiScaledHeight(),
                (int) Compat.hud("tickCount"), ChatComponent.DisplayMode.FOREGROUND);
        ClickEvent event = finder.result() == null ? null : finder.result().getClickEvent();
        switch (event) {
            case null -> {
                // nothing happens
            }
            case ClickEvent.OpenUrl open -> throw leaves(event, open.uri().toString());
            case ClickEvent.OpenFile open -> throw leaves(event, open.path());
            case ClickEvent.CopyToClipboard copy -> throw leaves(event, copy.value());
            case ClickEvent.SuggestCommand suggest ->
                    throw new RpcException("It only writes into the chat field. Send it yourself: " + suggest.command());
            default -> {
                // the server gets it
            }
        }
    }

    private static RpcException leaves(ClickEvent event, String value) {
        return new RpcException("It isn't clicked, since it leaves the game: " + event.action().getSerializedName() + " " + value);
    }

    /**
     * Closes the chat if {@link #hover} has opened it, so that the player can go on.
     */
    static void closeChat() {
        if (openedChat != null && Compat.screen() == openedChat) {
            Compat.closeScreen();
        }
        openedChat = null;
    }

    /**
     * Takes the mouse away from the menus, as if it had never been moved.
     */
    static void reset() {
        held = null;
        openedChat = null;
        at = null;
        place(new Point(0, 0));
    }
}
