package com.replaymod.core.versions;

import com.replaymod.core.mixin.GuiScreenAccessor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;

import java.util.AbstractList;
import java.util.List;

/**
 * A live view of the widgets of a screen, like the list which Fabric API returns from {@code Screens.getButtons}.
 * A screen keeps each widget in three lists. An insert or a removal through this view changes all three.
 */
public class ScreenButtons extends AbstractList<AbstractWidget> {
    private final List<Renderable> renderables;
    private final List<NarratableEntry> narratables;
    private final List<GuiEventListener> children;

    public ScreenButtons(Screen screen) {
        GuiScreenAccessor accessor = (GuiScreenAccessor) screen;
        this.renderables = screen.renderables;
        this.narratables = accessor.getNarratables();
        this.children = accessor.getChildrenList();
    }

    @Override
    public AbstractWidget get(int index) {
        int listIndex = listIndex(renderables, index);
        if (listIndex == renderables.size()) {
            throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + size());
        }
        return (AbstractWidget) renderables.get(listIndex);
    }

    @Override
    public int size() {
        int size = 0;
        for (Renderable renderable : renderables) {
            if (renderable instanceof AbstractWidget) {
                size++;
            }
        }
        return size;
    }

    @Override
    public void add(int index, AbstractWidget widget) {
        renderables.add(listIndex(renderables, index), widget);
        narratables.add(listIndex(narratables, index), widget);
        children.add(listIndex(children, index), widget);
    }

    @Override
    public AbstractWidget remove(int index) {
        AbstractWidget widget = get(index);
        renderables.remove(widget);
        narratables.remove(widget);
        children.remove(widget);
        return widget;
    }

    /**
     * Returns the position in the given list of the widget with the given index.
     * Returns the size of the list when the index is one after the last widget.
     */
    private static int listIndex(List<?> list, int index) {
        int widgets = 0;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i) instanceof AbstractWidget) {
                if (widgets == index) {
                    return i;
                }
                widgets++;
            }
        }
        if (widgets == index) {
            return list.size();
        }
        throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + widgets);
    }
}
