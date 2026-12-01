package com.replaymod.core.mixin;

import net.minecraft.client.gui.screen.Screen;
import org.spongepowered.asm.mixin.Mixin;

//#if MC>=11700
//$$ import net.minecraft.client.gui.Drawable;
//$$ import net.minecraft.client.gui.Element;
//$$ import net.minecraft.client.gui.Selectable;
//#else
//#endif

//#if MC>=11400
import net.minecraft.client.gui.widget.AbstractButtonWidget;
import org.spongepowered.asm.mixin.gen.Invoker;
//#else
//$$ import net.minecraft.client.gui.GuiButton;
//$$ import org.spongepowered.asm.mixin.gen.Accessor;
//$$ import java.util.List;
//#endif

@Mixin(Screen.class)
public interface GuiScreenAccessor {
    //#if MC>=11700
    //$$ @Invoker("addDrawableChild")
    //$$ <T extends Element & Drawable & Selectable> T invokeAddButton(T drawableElement);
    //#if NEOFORGE>=1
    //$$ @org.spongepowered.asm.mixin.gen.Accessor("children")
    //$$ java.util.List<net.minecraft.client.gui.components.events.GuiEventListener> getChildrenList();
    //$$ @org.spongepowered.asm.mixin.gen.Accessor("narratables")
    //$$ java.util.List<net.minecraft.client.gui.narration.NarratableEntry> getNarratables();
    //#endif
    //#elseif MC>=11400
    @Invoker
    <T extends AbstractButtonWidget> T invokeAddButton(T button);
    //#else
    //$$ @Accessor("buttonList")
    //$$ List<GuiButton> getButtons();
    //#endif
}
