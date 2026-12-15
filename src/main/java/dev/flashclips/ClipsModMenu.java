package dev.flashclips;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import net.fabricmc.loader.api.FabricLoader;

/** Mod Menu integration: the settings button for Clips. Uses Cloth Config's screen when it's installed, a plain one otherwise. */
public class ClipsModMenu implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        if (FabricLoader.getInstance().isModLoaded("cloth-config")) return ClipsConfigScreen::create;
        return ClipsSettingsScreen::new;
    }
}
