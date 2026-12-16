package com.minezone.auth.client;

import com.minezone.auth.early.ModChoices;
import net.minecraft.client.Minecraft;

import java.util.function.Predicate;

/** A display filter for one MineZone login. Both maps keep their data and normal lifecycle. */
public enum MapPresentation {
    UNMANAGED, JOURNEY, XAERO;

    static MapPresentation of(ModChoices choices, Predicate<String> loaded) {
        if (choices.prompt() || !MapChoicePreferences.instant(choices, choices.maps(), loaded)) return UNMANAGED;
        return choices.selected().contains("journeymap") ? JOURNEY : XAERO;
    }

    public static MapPresentation current() {
        return ChoiceMenu.presentation(Minecraft.getInstance());
    }
}
