package com.natan.vortex.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.natan.vortex.VortexClient;
import com.natan.vortex.gui.ClickGuiScreen;
import com.natan.vortex.module.Module;
import com.natan.vortex.setting.Setting;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;

public class ConfigManager {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private final Path file = FabricLoader.getInstance().getConfigDir().resolve("vortex.json");

    public void save() { save(file); }

    public void load() { load(file); }

    public Path presetPath(String name) {
        return FabricLoader.getInstance().getConfigDir().resolve("vortex-presets").resolve(name.replaceAll("[^a-zA-Z0-9_-]", "") + ".json");
    }

    public java.util.List<String> presets() {
        try (var st = Files.list(FabricLoader.getInstance().getConfigDir().resolve("vortex-presets"))) {
            return st.map(p -> p.getFileName().toString().replace(".json", "")).sorted().toList();
        } catch (Exception e) { return java.util.List.of(); }
    }

    public void save(Path file) {
        try {
            JsonObject root = new JsonObject();
            JsonObject mods = new JsonObject();
            for (Module m : VortexClient.modules.all()) {
                JsonObject o = new JsonObject();
                o.addProperty("enabled", m.isEnabled());
                o.addProperty("key", m.key);
                o.addProperty("hud", m.showInHud);
                o.addProperty("hold", m.holdBind);
                JsonObject s = new JsonObject();
                for (Setting<?> setting : m.settings) s.add(setting.name, setting.toJson());
                o.add("settings", s);
                mods.add(m.name, o);
            }
            root.add("modules", mods);
            root.add("panels", ClickGuiScreen.savePanels());
            if (file.equals(this.file)) root.add("extras", saveExtras()); // not in presets: loading one must not replace these
            Files.createDirectories(file.getParent());
            // write to a temp file and swap it in, so a crash mid-save can't leave a truncated config
            writeAtomic(file, GSON.toJson(root));
        } catch (Exception e) {
            VortexClient.LOG.error("Failed to save config", e);
        }
    }

    /** Writes text to a temp file and swaps it in, so a crash mid-save never leaves a truncated file. */
    public static void writeAtomic(Path file, String text) throws java.io.IOException {
        writeAtomic(file, text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    public static void writeAtomic(Path file, byte[] data) throws java.io.IOException {
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.write(tmp, data);
        try {
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public void load(Path file) {
        if (!Files.exists(file)) return;
        try {
            JsonObject root = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            JsonObject mods = root.getAsJsonObject("modules");
            if (mods != null) for (Module m : VortexClient.modules.all()) {
                try {
                JsonElement e = mods.get(m.name);
                if (e == null || !e.isJsonObject()) continue;
                JsonObject o = e.getAsJsonObject();
                if (o.has("key")) m.key = o.get("key").getAsInt();
                if (o.has("hud")) m.showInHud = o.get("hud").getAsBoolean();
                if (o.has("hold")) m.holdBind = o.get("hold").getAsBoolean();
                JsonObject s = o.has("settings") && o.get("settings").isJsonObject() ? o.getAsJsonObject("settings") : null;
                if (s != null) for (Setting<?> setting : m.settings) {
                    JsonElement v = s.get(setting.name);
                    if (v != null) try { setting.fromJson(v); } catch (Exception ex) { VortexClient.LOG.warn("Bad config value {}.{}", m.name, setting.name, ex); }
                }
                // Enable last, after settings are loaded. Modules needing a world will just idle until one exists.
                if (o.has("enabled") && !m.holdBind && !(m instanceof com.natan.vortex.module.pathing.ProcessModule)) m.setEnabled(o.get("enabled").getAsBoolean());
                } catch (Exception ex) { VortexClient.LOG.warn("Bad config entry for {}", m.name, ex); }
            }
            if (root.has("panels")) ClickGuiScreen.loadPanels(root.getAsJsonObject("panels"));
            if (file.equals(this.file) && root.has("extras")) try { loadExtras(root.getAsJsonObject("extras")); }
            catch (Exception ex) { VortexClient.LOG.warn("Bad config extras", ex); }
        } catch (Exception e) {
            VortexClient.LOG.error("Failed to load config", e);
            // keep the broken file: the next save would otherwise overwrite it with defaults
            if (file.equals(this.file)) try { Files.copy(file, file.resolveSibling("vortex.json.corrupt-" + System.currentTimeMillis() / 1000)); } catch (Exception ignored) {}
        }
    }

    /** Things set by chat commands: .suffix, .spam and the "Custom" mine list. */
    private static JsonObject saveExtras() {
        JsonObject ex = new JsonObject();
        ex.addProperty("chatSuffix", com.natan.vortex.module.client.ChatSuffix.suffix);
        var spam = new com.google.gson.JsonArray();
        for (String msg : com.natan.vortex.module.player.Spammer.messages) spam.add(msg);
        ex.add("spam", spam);
        var mine = new com.google.gson.JsonArray();
        for (var b : com.natan.vortex.util.BlockSets.custom) mine.add(com.natan.vortex.memory.WorldMemory.id(b));
        ex.add("mineBlocks", mine);
        return ex;
    }

    private static void loadExtras(JsonObject ex) {
        if (ex.has("chatSuffix")) com.natan.vortex.module.client.ChatSuffix.suffix = ex.get("chatSuffix").getAsString();
        if (ex.has("spam")) {
            com.natan.vortex.module.player.Spammer.messages.clear();
            for (JsonElement e : ex.getAsJsonArray("spam")) com.natan.vortex.module.player.Spammer.messages.add(e.getAsString());
        }
        if (ex.has("mineBlocks")) {
            java.util.Set<net.minecraft.world.level.block.Block> set = new java.util.HashSet<>();
            for (JsonElement e : ex.getAsJsonArray("mineBlocks"))
                net.minecraft.core.registries.BuiltInRegistries.BLOCK.getOptional(net.minecraft.resources.Identifier.withDefaultNamespace(e.getAsString())).ifPresent(set::add);
            com.natan.vortex.util.BlockSets.custom = set;
        }
    }
}
