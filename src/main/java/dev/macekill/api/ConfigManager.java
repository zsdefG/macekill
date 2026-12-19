package dev.macekill.api;

import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * Host facade over the pure {@link ConfigEngine}: owns the registered module codecs and the real
 * {@code config/Mace_config} directory, and calls {@link MaceApi#saveAll()} after a successful
 * apply so loaded values survive a restart.
 *
 * <p>Folder creation and storage belong to MaceKill; each module project registers a
 * {@link ConfigModule} codec and exposes its own {@code /mace... config} command. MaceGUI drives
 * preview/apply through {@link MaceApi#planConfig(String)} and
 * {@link MaceApi#applyConfigPlan(String, Collection)}.</p>
 */
public final class ConfigManager {

    public static final String FOLDER_NAME = ConfigEngine.FOLDER_NAME;
    public static final String MODULE_FILE_FORMAT = ConfigEngine.MODULE_FILE_FORMAT;
    public static final String ALL_FILE_FORMAT = ConfigEngine.ALL_FILE_FORMAT;
    public static final int FORMAT_VERSION = ConfigEngine.FORMAT_VERSION;
    public static final int MAX_NAME_LENGTH = ConfigEngine.MAX_NAME_LENGTH;

    private static final LinkedHashMap<String, ConfigModule> MODULES = new LinkedHashMap<>();

    private ConfigManager() {
    }

    public static synchronized void register(ConfigModule module) {
        if (module == null || module.id() == null || module.id().isBlank()) {
            return;
        }
        if (MODULES.containsKey(module.id())) {
            System.err.println("[MaceConfig] replacing config module codec: " + module.id());
        }
        MODULES.put(module.id(), module);
    }

    /** Registered modules in a stable family order (unknown ids keep registration order at the end). */
    public static synchronized List<ConfigModule> modules() {
        return new ConfigEngine(directory(), new ArrayList<>(MODULES.values())).modules();
    }

    public static synchronized ConfigModule module(String id) {
        return id == null ? null : MODULES.get(id);
    }

    /** The shared folder; created on first use, and eagerly at MaceKill startup. */
    public static Path directory() {
        Path dir = FabricLoader.getInstance().getConfigDir().resolve(FOLDER_NAME);
        try {
            Files.createDirectories(dir);
        } catch (IOException exception) {
            System.err.println("[MaceConfig] failed to create " + dir + ": " + exception);
        }
        return dir;
    }

    private static ConfigEngine engine() {
        List<ConfigModule> modules;
        synchronized (ConfigManager.class) {
            modules = new ArrayList<>(MODULES.values());
        }
        return new ConfigEngine(directory(), modules);
    }

    public static List<ConfigEngine.ConfigFileInfo> listFiles() {
        return engine().listFiles();
    }

    public static String saveModule(String moduleId, String rawName) {
        return engine().saveModule(moduleId, rawName);
    }

    public static String saveAll(String rawName) {
        return engine().saveAll(rawName);
    }

    public static ConfigEngine.Plan plan(String rawName) {
        return engine().plan(rawName);
    }

    /** Applies selected modules from a plan and persists; returns the user-facing summary. */
    public static String applyPlan(String rawName, Collection<String> selectedModuleIds) {
        String message = engine().applyPlan(rawName, selectedModuleIds).message();
        MaceApi.saveAll();
        return message;
    }

    public static String loadModule(String moduleId, String rawName) {
        String message = engine().loadModule(moduleId, rawName);
        MaceApi.saveAll();
        return message;
    }

    public static String loadAll(String rawName) {
        String message = engine().loadAll(rawName);
        MaceApi.saveAll();
        return message;
    }

    public static boolean exists(String rawName) {
        return engine().exists(rawName);
    }

    public static String normalizeName(String rawName) {
        return ConfigEngine.normalizeName(rawName);
    }

    public static boolean isAllowedNameChar(char c) {
        return ConfigEngine.isAllowedNameChar(c);
    }

    public static String rename(String oldRawName, String newRawName) {
        return engine().rename(oldRawName, newRawName);
    }

    public static String delete(String rawName) {
        return engine().delete(rawName);
    }
}
