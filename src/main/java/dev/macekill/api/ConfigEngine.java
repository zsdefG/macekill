package dev.macekill.api;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure file-backed configuration engine: no Minecraft or Fabric classes, only a directory,
 * registered {@link ConfigModule} codecs and Gson. The MaceApi facade supplies the real
 * {@code config/Mace_config} directory and calls {@code MaceApi.saveAll()} after a successful
 * apply; unit tests construct it against a temporary directory.
 *
 * <p>Commands: {@link #saveModule}, {@link #saveAll}, {@link #plan} (metadata-only preview),
 * {@link #applyPlan} (apply a chosen subset), {@link #loadModule}/{@link #loadAll}, {@link #rename},
 * {@link #delete}, {@link #listFiles}. Before every apply the current live settings are backed up
 * into {@code _backup/before-load-*.json}; applying captures snapshots and rolls back already
 * applied modules when a later module fails. Contents carry a per-module {@code schemaVersion} and
 * pass through {@link ConfigModule#migrate} before validation when older than the module's
 * current schema.</p>
 */
public final class ConfigEngine {

    public static final String FOLDER_NAME = "Mace_config";
    public static final String MODULE_FILE_FORMAT = "mace-module";
    public static final String ALL_FILE_FORMAT = "mace-all";
    public static final int FORMAT_VERSION = 1;
    /** Maximum length of a normalised file name, including the {@code .json} suffix. */
    public static final int MAX_NAME_LENGTH = 64;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final String[] DISPLAY_ORDER = {"macekill", "maceaura", "macetarget", "macegui"};
    private static final int MAX_FILE_BYTES = 1_048_576;
    private static final int MAX_BACKUPS = 30;
    private static final DateTimeFormatter BACKUP_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");
    private static final String INVALID_NAME_CHARS = "/\\:*?\"<>|";
    private static final String[] RESERVED_WINDOWS_NAMES = {
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
    };

    /** Preview for one module section of a config file. */
    public record ModulePlan(String moduleId, String displayName, boolean installed,
                             int schemaVersion, int currentSchemaVersion, boolean migrated,
                             int changes, int entries, List<String> changedKeys, String error) {
        public boolean selectable() {
            return installed && error == null;
        }
    }

    /** Preview of a config file: which modules it contains and what applying each would change. */
    public record Plan(String fileName, String format, String moduleId, List<ModulePlan> modules) {
        public boolean isAll() {
            return ALL_FILE_FORMAT.equals(format);
        }

        public boolean isModule() {
            return MODULE_FILE_FORMAT.equals(format);
        }

        public List<ModulePlan> selectableModules() {
            List<ModulePlan> out = new ArrayList<>();
            for (ModulePlan module : modules) {
                if (module.selectable()) {
                    out.add(module);
                }
            }
            return out;
        }
    }

    /** Result of applying a plan. */
    public record ApplyResult(String message, List<String> appliedModules, int entries, String backupFile) {
    }

    /** Classification and summary of one file in {@code Mace_config}. */
    public record ConfigFileInfo(String fileName, String format, String moduleId, String displayName,
                                 List<String> moduleNames, int entries, String error) {
        public boolean isAll() {
            return ALL_FILE_FORMAT.equals(format);
        }

        public boolean isModule() {
            return MODULE_FILE_FORMAT.equals(format);
        }

        public String kindLabel() {
            if (isAll()) {
                return "全体";
            }
            return isModule() ? displayName : "未知";
        }

        public String summary() {
            if (error != null && !error.isEmpty()) {
                return error;
            }
            if (isAll()) {
                String names = moduleNames.isEmpty() ? "无" : String.join("、", moduleNames);
                return "全体 " + moduleNames.size() + " 个模块（" + names + "）· " + entries + " 项";
            }
            if (isModule()) {
                return displayName + " 模块 · " + entries + " 项";
            }
            return "无法识别";
        }
    }

    private final Path directory;
    private final LinkedHashMap<String, ConfigModule> modules = new LinkedHashMap<>();

    public ConfigEngine(Path directory, Collection<? extends ConfigModule> registered) {
        this.directory = directory.toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.directory);
        } catch (IOException exception) {
            System.err.println("[MaceConfig] failed to create " + this.directory + ": " + exception);
        }
        Map<String, ConfigModule> byId = new LinkedHashMap<>();
        if (registered != null) {
            for (ConfigModule module : registered) {
                if (module != null && module.id() != null && !module.id().isBlank()) {
                    byId.put(module.id(), module);
                }
            }
        }
        for (String id : DISPLAY_ORDER) {
            ConfigModule module = byId.get(id);
            if (module != null) {
                modules.put(id, module);
            }
        }
        for (Map.Entry<String, ConfigModule> entry : byId.entrySet()) {
            if (!modules.containsKey(entry.getKey())) {
                modules.put(entry.getKey(), entry.getValue());
            }
        }
    }

    public Path directory() {
        return directory;
    }

    public List<ConfigModule> modules() {
        return List.copyOf(modules.values());
    }

    public ConfigModule module(String id) {
        return id == null ? null : modules.get(id);
    }

    public Path backupDirectory() {
        return directory.resolve("_backup");
    }

    // ------------------------------------------------------------------ naming

    /** Whether a typed character can appear in a config file name (shared with the GUI input). */
    public static boolean isAllowedNameChar(char c) {
        return c >= 32 && c != 127 && !Character.isISOControl(c) && INVALID_NAME_CHARS.indexOf(c) < 0;
    }

    private static boolean isReservedWindowsName(String baseName) {
        String upper = baseName.toUpperCase(Locale.ROOT);
        for (String reserved : RESERVED_WINDOWS_NAMES) {
            if (upper.equals(reserved)) {
                return true;
            }
        }
        return false;
    }

    /** Trims, validates and appends {@code .json} when missing, returning the on-disk name. */
    public static String normalizeName(String rawName) {
        if (rawName == null || rawName.trim().isEmpty()) {
            throw new ConfigException("文件名不能为空");
        }
        String name = rawName.trim();
        if (name.equals(".") || name.equals("..")) {
            throw new ConfigException("文件名无效：" + name);
        }
        for (int i = 0; i < name.length(); i++) {
            if (!isAllowedNameChar(name.charAt(i))) {
                throw new ConfigException("文件名包含非法字符（不能包含路径分隔符 / \\ : * ? \" < > |）");
            }
        }
        if (name.endsWith(".")) {
            throw new ConfigException("文件名不能以句点结尾");
        }
        if (!name.toLowerCase(Locale.ROOT).endsWith(".json")) {
            name += ".json";
        }
        int dot = name.indexOf('.');
        String base = dot < 0 ? name : name.substring(0, dot);
        if (isReservedWindowsName(base)) {
            throw new ConfigException("文件名不能使用 Windows 保留名：" + base);
        }
        if (name.length() > MAX_NAME_LENGTH) {
            throw new ConfigException("文件名过长（最多 " + MAX_NAME_LENGTH + " 字符，含 .json）");
        }
        return name;
    }

    private Path resolveFile(String fileName) {
        return directory.resolve(fileName);
    }

    public boolean exists(String rawName) {
        String fileName = normalizeName(rawName);
        return Files.isRegularFile(resolveFile(fileName));
    }

    // ------------------------------------------------------------------ save

    public String saveModule(String moduleId, String rawName) {
        ConfigModule module = requireModule(moduleId);
        String fileName = normalizeName(rawName);
        boolean existed = Files.isRegularFile(resolveFile(fileName));
        JsonObject root = new JsonObject();
        root.addProperty("format", MODULE_FILE_FORMAT);
        root.addProperty("version", FORMAT_VERSION);
        root.addProperty("module", module.id());
        root.addProperty("name", module.displayName());
        root.add("content", exportContent(module));
        writeRoot(fileName, root);
        return "已保存 " + module.displayName() + " 模块配置：" + FOLDER_NAME + "/" + fileName
                + (existed ? "（已覆盖同名文件）" : "（仅此模块）");
    }

    public String saveAll(String rawName) {
        String fileName = normalizeName(rawName);
        boolean existed = Files.isRegularFile(resolveFile(fileName));
        JsonObject modulesJson = new JsonObject();
        List<String> names = new ArrayList<>();
        for (ConfigModule module : modules.values()) {
            modulesJson.add(module.id(), exportContent(module));
            names.add(module.displayName());
        }
        JsonObject root = new JsonObject();
        root.addProperty("format", ALL_FILE_FORMAT);
        root.addProperty("version", FORMAT_VERSION);
        root.add("modules", modulesJson);
        writeRoot(fileName, root);
        String list = names.isEmpty() ? "无模块" : String.join("、", names);
        return "已保存全体配置：" + FOLDER_NAME + "/" + fileName + "（" + names.size() + " 个模块：" + list
                + (existed ? "；已覆盖同名文件" : "") + "）";
    }

    // ------------------------------------------------------------------ plan / preview

    /** Builds a metadata-only preview for {@code rawName}; throws when the file is unreadable. */
    public Plan plan(String rawName) {
        return prepare(rawName).info();
    }

    private record PreparedModule(ModulePlan plan, JsonObject content) {
    }

    private record PreparedPlan(Plan info, Map<String, JsonObject> contents) {
    }

    private PreparedPlan prepare(String rawName) {
        String fileName = normalizeName(rawName);
        JsonObject root = readRoot(fileName);
        String format = formatOf(root, fileName);
        checkVersion(root, fileName);
        if (MODULE_FILE_FORMAT.equals(format)) {
            String owner = stringField(root, "module", fileName);
            JsonObject content = contentOf(root, fileName);
            PreparedModule prepared = prepareModule(module(owner), owner, content);
            Plan info = new Plan(fileName, MODULE_FILE_FORMAT, owner, List.of(prepared.plan()));
            Map<String, JsonObject> contents = new LinkedHashMap<>();
            if (prepared.content() != null) {
                contents.put(owner, prepared.content());
            }
            return new PreparedPlan(info, contents);
        }
        if (ALL_FILE_FORMAT.equals(format)) {
            JsonElement modulesElement = root.get("modules");
            if (modulesElement == null || !modulesElement.isJsonObject()) {
                throw new ConfigException("全体配置缺少 modules 对象：" + fileName);
            }
            JsonObject modulesJson = modulesElement.getAsJsonObject();
            List<ModulePlan> plans = new ArrayList<>();
            Map<String, JsonObject> contents = new LinkedHashMap<>();
            Set<String> seen = new LinkedHashSet<>();
            for (ConfigModule module : modules.values()) {
                JsonElement section = modulesJson.get(module.id());
                if (section == null) {
                    continue;
                }
                seen.add(module.id());
                PreparedModule prepared = preparedSection(module, section, fileName);
                plans.add(prepared.plan());
                if (prepared.content() != null) {
                    contents.put(module.id(), prepared.content());
                }
            }
            for (String key : modulesJson.keySet()) {
                if (seen.contains(key)) {
                    continue;
                }
                JsonElement section = modulesJson.get(key);
                int entries = section != null && section.isJsonObject()
                        ? countLeaves(section.getAsJsonObject(), "schemaVersion") : 0;
                plans.add(new ModulePlan(key, key, false, 0, 0, false, 0, entries, List.of(),
                        "未安装该模块，加载时将跳过"));
            }
            return new PreparedPlan(new Plan(fileName, ALL_FILE_FORMAT, "", List.copyOf(plans)), contents);
        }
        throw new ConfigException("无法识别的配置文件格式：" + fileName);
    }

    private PreparedModule preparedSection(ConfigModule module, JsonElement section, String fileName) {
        if (section == null || !section.isJsonObject()) {
            return new PreparedModule(new ModulePlan(module.id(), module.displayName(), true, 0,
                    module.schemaVersion(), false, 0, 0, List.of(),
                    "配置节损坏（不是对象）：" + fileName), null);
        }
        return prepareModule(module, module.id(), section.getAsJsonObject());
    }

    private PreparedModule prepareModule(ConfigModule module, String moduleId, JsonObject rawContent) {
        String display = module == null ? moduleId : module.displayName();
        int rawEntries = countContentLeaves(rawContent);
        if (module == null) {
            return new PreparedModule(new ModulePlan(moduleId, moduleId, false, 0, 0, false, 0, rawEntries,
                    List.of(), "未安装该模块，加载时将跳过"), null);
        }
        int fromVersion = 0;
        try {
            JsonObject content = rawContent.deepCopy();
            fromVersion = readSchemaVersion(content);
            int currentVersion = module.schemaVersion();
            if (fromVersion > currentVersion) {
                return new PreparedModule(new ModulePlan(module.id(), module.displayName(), true,
                        fromVersion, currentVersion, false, 0, rawEntries, List.of(),
                        "配置 schema 版本 " + fromVersion + " 高于模块支持的 " + currentVersion
                                + "，请更新 " + module.displayName()), null);
            }
            boolean migrated = fromVersion < currentVersion;
            if (migrated) {
                module.migrate(content, fromVersion);
            }
            content.addProperty("schemaVersion", currentVersion);
            module.validateContent(content);

            JsonObject currentState = exportContent(module);
            JsonObject targetCompare = content.deepCopy();
            targetCompare.remove("schemaVersion");
            JsonObject currentCompare = currentState.deepCopy();
            currentCompare.remove("schemaVersion");
            List<String> changes = new ArrayList<>();
            diff(currentCompare, targetCompare, "", changes);
            int entries = countContentLeaves(targetCompare);
            return new PreparedModule(new ModulePlan(module.id(), module.displayName(), true,
                    fromVersion, currentVersion, migrated, changes.size(), entries,
                    List.copyOf(changes), null), content);
        } catch (RuntimeException exception) {
            String detail = exception.getMessage() == null ? exception.getClass().getSimpleName()
                    : exception.getMessage();
            return new PreparedModule(new ModulePlan(module.id(), module.displayName(), true,
                    fromVersion, module.schemaVersion(), false, 0, rawEntries, List.of(), detail), null);
        }
    }

    private static int readSchemaVersion(JsonObject content) {
        JsonElement element = content.get("schemaVersion");
        if (element == null) {
            return 1;
        }
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("schemaVersion 字段不是数字");
        }
        int value;
        try {
            value = element.getAsInt();
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("schemaVersion 字段不是整数");
        }
        if (value < 1) {
            throw new IllegalArgumentException("schemaVersion 必须 ≥ 1");
        }
        return value;
    }

    // ------------------------------------------------------------------ apply / load

    /**
     * Builds a preview and applies only {@code selectedModuleIds}. A null collection means every
     * selectable module; an empty collection is rejected. Current live settings are backed up
     * first, and already-applied modules are rolled back if a later one fails.
     */
    public ApplyResult applyPlan(String rawName, Collection<String> selectedModuleIds) {
        PreparedPlan prepared = prepare(rawName);
        List<ModulePlan> selected = select(prepared.info(), selectedModuleIds);
        if (selected.isEmpty()) {
            throw new ConfigException("没有勾选任何可加载的模块");
        }
        List<String> names = new ArrayList<>();
        for (ModulePlan module : selected) {
            names.add(module.displayName());
        }
        String prefix = prepared.info().isModule()
                ? "已加载 " + names.get(0) + " 模块配置：" + prepared.info().fileName()
                : "已加载所选模块：" + String.join("、", names) + "（" + prepared.info().fileName() + "）";
        return applyPrepared(prepared, selected, prefix);
    }

    public String loadModule(String moduleId, String rawName) {
        ConfigModule requested = requireModule(moduleId);
        PreparedPlan prepared = prepare(rawName);
        Plan info = prepared.info();
        if (info.isModule() && !info.moduleId().equals(moduleId)) {
            throw new ConfigException("该文件是 " + displayName(info.moduleId()) + " 模块配置，不能作为 "
                    + requested.displayName() + " 的配置加载");
        }
        ModulePlan target = null;
        for (ModulePlan module : info.modules()) {
            if (module.moduleId().equals(moduleId)) {
                target = module;
                break;
            }
        }
        if (target == null) {
            throw new ConfigException("全体配置 " + info.fileName() + " 中没有 " + requested.displayName() + " 模块");
        }
        if (!target.selectable()) {
            throw new ConfigException("无法加载 " + target.displayName() + " 模块："
                    + (target.error() == null ? "不可用" : target.error()));
        }
        String prefix = info.isModule()
                ? "已加载 " + target.displayName() + " 模块配置：" + info.fileName()
                : "已从全体配置 " + info.fileName() + " 加载 " + target.displayName() + " 模块";
        return applyPrepared(prepared, List.of(target), prefix).message();
    }

    public String loadAll(String rawName) {
        PreparedPlan prepared = prepare(rawName);
        Plan info = prepared.info();
        List<ModulePlan> selected = info.selectableModules();
        if (selected.isEmpty()) {
            String reasons = describeProblems(info);
            throw new ConfigException("没有可加载的模块" + (reasons.isEmpty() ? "" : "：" + reasons));
        }
        List<String> names = new ArrayList<>();
        for (ModulePlan module : selected) {
            names.add(module.displayName());
        }
        String prefix;
        if (info.isModule()) {
            prefix = "已加载 " + names.get(0) + " 模块配置：" + info.fileName();
        } else {
            prefix = "已加载全体配置：" + info.fileName() + "（" + String.join("、", names) + "）";
        }
        List<String> skipped = new ArrayList<>();
        for (ModulePlan module : info.modules()) {
            if (module.selectable()) {
                continue;
            }
            String label = module.installed() ? module.displayName() : module.moduleId();
            String reason = module.installed() ? "（" + (module.error() == null ? "不可用" : module.error()) + "）"
                    : "（未安装）";
            skipped.add(label + reason);
        }
        if (!skipped.isEmpty()) {
            prefix += "；跳过：" + String.join("、", skipped);
        }
        return applyPrepared(prepared, selected, prefix).message();
    }

    private List<ModulePlan> select(Plan info, Collection<String> requested) {
        if (requested == null) {
            return info.selectableModules();
        }
        if (requested.isEmpty()) {
            return List.of();
        }
        Set<String> wanted = new LinkedHashSet<>(requested);
        List<ModulePlan> selected = new ArrayList<>();
        for (ModulePlan module : info.modules()) {
            if (!wanted.contains(module.moduleId())) {
                continue;
            }
            wanted.remove(module.moduleId());
            if (!module.selectable()) {
                String reason = module.error() == null
                        ? (module.installed() ? "不可用" : "未安装该模块") : module.error();
                throw new ConfigException(module.displayName() + " 无法加载：" + reason);
            }
            selected.add(module);
        }
        if (!wanted.isEmpty()) {
            throw new ConfigException("配置文件中没有请求加载的模块：" + String.join("、", wanted));
        }
        return selected;
    }

    private ApplyResult applyPrepared(PreparedPlan prepared, List<ModulePlan> selected, String prefix) {
        // Snapshot every selected module before touching anything.
        Map<ConfigModule, JsonObject> snapshots = new LinkedHashMap<>();
        for (ModulePlan plan : selected) {
            ConfigModule module = requireModule(plan.moduleId());
            JsonObject content = prepared.contents().get(plan.moduleId());
            if (content == null) {
                throw new ConfigException(plan.displayName() + " 模块配置缺少可应用的内容");
            }
            snapshots.put(module, exportContent(module));
        }

        String backupFile = backupCurrentState();
        List<ConfigModule> applied = new ArrayList<>();
        List<String> appliedNames = new ArrayList<>();
        int totalEntries = 0;
        try {
            for (ModulePlan plan : selected) {
                ConfigModule module = requireModule(plan.moduleId());
                JsonObject content = prepared.contents().get(plan.moduleId());
                module.importContent(content);
                applied.add(module);
                appliedNames.add(module.displayName());
                totalEntries += plan.entries();
            }
        } catch (RuntimeException failure) {
            rollback(applied, snapshots);
            String detail = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
            throw new ConfigException("应用配置失败：" + detail + "；已回滚本次已加载的模块");
        }
        String message = prefix + "（" + totalEntries + " 项；已自动备份当前状态：" + backupFile + "）";
        return new ApplyResult(message, List.copyOf(appliedNames), totalEntries, backupFile);
    }

    private void rollback(List<ConfigModule> applied, Map<ConfigModule, JsonObject> snapshots) {
        for (int i = applied.size() - 1; i >= 0; i--) {
            ConfigModule module = applied.get(i);
            JsonObject snapshot = snapshots.get(module);
            if (snapshot == null) {
                continue;
            }
            try {
                module.importContent(snapshot);
            } catch (RuntimeException exception) {
                System.err.println("[MaceConfig] rollback failed for " + module.id() + ": " + exception);
            }
        }
    }

    /**
     * Writes the current live settings of all registered modules into
     * {@code _backup/before-load-<timestamp>.json} and prunes old snapshots. Returns the path
     * relative to {@code Mace_config}.
     */
    public String backupCurrentState() {
        Path backupDir = backupDirectory();
        try {
            Files.createDirectories(backupDir);
            JsonObject modulesJson = new JsonObject();
            for (ConfigModule module : modules.values()) {
                modulesJson.add(module.id(), exportContent(module));
            }
            JsonObject root = new JsonObject();
            root.addProperty("format", ALL_FILE_FORMAT);
            root.addProperty("version", FORMAT_VERSION);
            root.add("modules", modulesJson);
            String base = "before-load-" + BACKUP_STAMP.format(LocalDateTime.now());
            String name = base + ".json";
            int suffix = 1;
            while (Files.exists(backupDir.resolve(name))) {
                name = base + "-" + suffix++ + ".json";
            }
            ConfigIo.writeString(backupDir.resolve(name), GSON.toJson(root));
            pruneBackups(backupDir);
            return "_backup/" + name;
        } catch (IOException | RuntimeException exception) {
            throw new ConfigException("无法创建加载前备份：" + exception.getMessage());
        }
    }

    private static void pruneBackups(Path backupDir) {
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(backupDir, "before-load-*.json")) {
            for (Path path : stream) {
                if (Files.isRegularFile(path)) {
                    files.add(path);
                }
            }
        } catch (IOException exception) {
            return;
        }
        if (files.size() <= MAX_BACKUPS) {
            return;
        }
        files.sort(Comparator.comparing(path -> path.getFileName().toString()));
        for (int i = 0; i < files.size() - MAX_BACKUPS; i++) {
            try {
                Files.deleteIfExists(files.get(i));
            } catch (IOException ignored) {
                // Pruning is best effort; a leftover backup is harmless.
            }
        }
    }

    // ------------------------------------------------------------------ manage files

    public List<ConfigFileInfo> listFiles() {
        List<ConfigFileInfo> result = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, "*.json")) {
            for (Path path : stream) {
                if (Files.isRegularFile(path)) {
                    result.add(inspect(path));
                }
            }
        } catch (IOException exception) {
            System.err.println("[MaceConfig] failed to list " + directory + ": " + exception);
        }
        result.sort(Comparator.comparing(ConfigFileInfo::fileName, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    private ConfigFileInfo inspect(Path path) {
        String fileName = path.getFileName().toString();
        try {
            JsonObject root = readRootFile(path, fileName);
            String format = formatOf(root, fileName);
            checkVersion(root, fileName);
            if (MODULE_FILE_FORMAT.equals(format)) {
                String id = stringField(root, "module", fileName);
                String storedName = root.has("name") && root.get("name").isJsonPrimitive()
                        ? root.get("name").getAsString() : id;
                ConfigModule module = module(id);
                String name = module != null ? module.displayName() : storedName;
                JsonObject content = contentOf(root, fileName);
                int entries = countContentLeaves(content);
                return new ConfigFileInfo(fileName, MODULE_FILE_FORMAT, id, name, List.of(name), entries, "");
            }
            if (ALL_FILE_FORMAT.equals(format)) {
                JsonElement modulesElement = root.get("modules");
                if (modulesElement == null || !modulesElement.isJsonObject()) {
                    return new ConfigFileInfo(fileName, "unknown", "", "未知", List.of(), 0,
                            "缺少 modules 对象");
                }
                JsonObject modulesJson = modulesElement.getAsJsonObject();
                List<String> names = new ArrayList<>();
                Set<String> seen = new LinkedHashSet<>();
                int entries = 0;
                for (ConfigModule module : modules.values()) {
                    JsonElement section = modulesJson.get(module.id());
                    if (section == null) {
                        continue;
                    }
                    seen.add(module.id());
                    names.add(module.displayName());
                    if (section.isJsonObject()) {
                        entries += countContentLeaves(section.getAsJsonObject());
                    }
                }
                for (String key : modulesJson.keySet()) {
                    if (seen.contains(key)) {
                        continue;
                    }
                    names.add(key);
                    JsonElement section = modulesJson.get(key);
                    if (section != null && section.isJsonObject()) {
                        entries += countContentLeaves(section.getAsJsonObject());
                    }
                }
                return new ConfigFileInfo(fileName, ALL_FILE_FORMAT, "", "全体", List.copyOf(names), entries, "");
            }
            return new ConfigFileInfo(fileName, "unknown", "", "未知", List.of(), 0, "无法识别的格式");
        } catch (RuntimeException exception) {
            return new ConfigFileInfo(fileName, "unknown", "", "未知", List.of(), 0, "无法识别或已损坏");
        }
    }

    public String rename(String oldRawName, String newRawName) {
        String oldName = normalizeName(oldRawName);
        String newName = normalizeName(newRawName);
        Path oldPath = resolveFile(oldName);
        if (!Files.isRegularFile(oldPath)) {
            throw new ConfigException("找不到配置文件：" + FOLDER_NAME + "/" + oldName);
        }
        if (oldName.equals(newName)) {
            return "文件名未变化：" + newName;
        }
        Path newPath = resolveFile(newName);
        if (Files.exists(newPath)) {
            throw new ConfigException("目标文件已存在：" + FOLDER_NAME + "/" + newName);
        }
        try {
            try {
                Files.move(oldPath, newPath, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException notSupported) {
                Files.move(oldPath, newPath);
            }
        } catch (IOException exception) {
            throw new ConfigException("重命名失败：" + exception.getMessage());
        }
        return "已重命名：" + oldName + " → " + newName;
    }

    public String delete(String rawName) {
        String fileName = normalizeName(rawName);
        Path path = resolveFile(fileName);
        if (!Files.isRegularFile(path)) {
            throw new ConfigException("找不到配置文件：" + FOLDER_NAME + "/" + fileName);
        }
        try {
            Files.delete(path);
        } catch (IOException exception) {
            throw new ConfigException("删除失败：" + exception.getMessage());
        }
        return "已删除配置：" + FOLDER_NAME + "/" + fileName;
    }

    // ------------------------------------------------------------------ internals

    private ConfigModule requireModule(String id) {
        ConfigModule module = module(id);
        if (module == null) {
            throw new ConfigException("未注册的模块配置：" + (id == null ? "?" : id));
        }
        return module;
    }

    private String displayName(String moduleId) {
        ConfigModule module = module(moduleId);
        return module == null ? moduleId : module.displayName();
    }

    private static String describeProblems(Plan info) {
        List<String> reasons = new ArrayList<>();
        for (ModulePlan module : info.modules()) {
            if (!module.selectable()) {
                reasons.add(module.displayName() + "：" + (module.error() == null ? "不可用" : module.error()));
            }
        }
        return String.join("；", reasons);
    }

    private static JsonObject exportContent(ConfigModule module) {
        try {
            JsonObject raw = module.exportContent();
            JsonObject copy = raw == null ? new JsonObject() : raw.deepCopy();
            copy.addProperty("schemaVersion", module.schemaVersion());
            return copy;
        } catch (RuntimeException exception) {
            throw new ConfigException(module.displayName() + " 模块导出失败：" + exception.getMessage());
        }
    }

    private void writeRoot(String fileName, JsonObject root) {
        try {
            Path target = resolveFile(fileName);
            Files.createDirectories(target.getParent());
            ConfigIo.writeString(target, GSON.toJson(root));
        } catch (IOException | RuntimeException exception) {
            throw new ConfigException("写入失败：" + exception.getMessage());
        }
    }

    private JsonObject readRoot(String fileName) {
        Path path = resolveFile(fileName);
        if (!Files.isRegularFile(path)) {
            throw new ConfigException("找不到配置文件：" + FOLDER_NAME + "/" + fileName
                    + "（先保存一份配置，或检查文件名与扩展名）");
        }
        return readRootFile(path, fileName);
    }

    private static JsonObject readRootFile(Path path, String fileName) {
        try {
            if (Files.size(path) > MAX_FILE_BYTES) {
                throw new ConfigException("配置文件过大（超过 1 MB）：" + fileName);
            }
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                JsonElement parsed = JsonParser.parseReader(reader);
                if (parsed == null || !parsed.isJsonObject()) {
                    throw new ConfigException("配置文件不是 JSON 对象：" + fileName);
                }
                return parsed.getAsJsonObject();
            }
        } catch (ConfigException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new ConfigException("读取配置失败：" + fileName + "（" + exception.getMessage() + "）");
        }
    }

    private static String formatOf(JsonObject root, String fileName) {
        if (root.has("format") && root.get("format").isJsonPrimitive()) {
            return root.get("format").getAsString();
        }
        if (root.has("modules") && root.get("modules").isJsonObject()) {
            return ALL_FILE_FORMAT;
        }
        if (root.has("module") && root.has("content") && root.get("content").isJsonObject()) {
            return MODULE_FILE_FORMAT;
        }
        throw new ConfigException("无法识别的配置文件格式：" + fileName
                + "（不是 Mace 模块配置或全体配置）");
    }

    private static void checkVersion(JsonObject root, String fileName) {
        JsonElement version = root.get("version");
        if (version == null) {
            return;
        }
        if (!version.isJsonPrimitive() || !version.getAsJsonPrimitive().isNumber()) {
            throw new ConfigException("配置 version 字段不是数字：" + fileName);
        }
        int value;
        try {
            value = version.getAsInt();
        } catch (NumberFormatException exception) {
            throw new ConfigException("配置 version 字段不是整数：" + fileName);
        }
        if (value > FORMAT_VERSION) {
            throw new ConfigException("配置版本 " + value + " 高于当前支持的版本 " + FORMAT_VERSION
                    + "，请更新 MaceKill：" + fileName);
        }
    }

    private static String stringField(JsonObject root, String key, String fileName) {
        JsonElement value = root.get(key);
        if (value == null || !value.isJsonPrimitive() || value.getAsString().isBlank()) {
            throw new ConfigException("配置缺少 " + key + " 字段：" + fileName);
        }
        return value.getAsString();
    }

    private static JsonObject contentOf(JsonObject root, String fileName) {
        JsonElement content = root.get("content");
        if (content == null || !content.isJsonObject()) {
            throw new ConfigException("模块配置缺少 content 对象：" + fileName);
        }
        return content.getAsJsonObject();
    }

    private static int countContentLeaves(JsonObject content) {
        return countLeaves(content, "schemaVersion");
    }

    private static int countLeaves(JsonElement element, String skipKey) {
        if (element == null) {
            return 0;
        }
        if (element.isJsonObject()) {
            int total = 0;
            for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) {
                if (skipKey != null && skipKey.equals(entry.getKey())) {
                    continue;
                }
                total += countLeaves(entry.getValue(), null);
            }
            return total;
        }
        if (element.isJsonArray()) {
            return 1;
        }
        return 1;
    }

    private static int countLeaves(JsonObject object, String skipKey) {
        return countLeaves((JsonElement) object, skipKey);
    }

    private static void diff(JsonElement current, JsonElement target, String path, List<String> out) {
        if (current == null && target == null) {
            return;
        }
        if (current == null || target == null) {
            out.add(prettyPath(path));
            return;
        }
        if (current.isJsonObject() && target.isJsonObject()) {
            JsonObject currentObject = current.getAsJsonObject();
            JsonObject targetObject = target.getAsJsonObject();
            Set<String> keys = new LinkedHashSet<>(currentObject.keySet());
            keys.addAll(targetObject.keySet());
            for (String key : keys) {
                String child = path.isEmpty() ? key : path + "." + key;
                diff(currentObject.get(key), targetObject.get(key), child, out);
            }
            return;
        }
        if (!sameValue(current, target)) {
            out.add(prettyPath(path));
        }
    }

    private static boolean sameValue(JsonElement a, JsonElement b) {
        if (a.isJsonPrimitive() && b.isJsonPrimitive()) {
            JsonPrimitive pa = a.getAsJsonPrimitive();
            JsonPrimitive pb = b.getAsJsonPrimitive();
            if (pa.isNumber() && pb.isNumber()) {
                return Double.compare(pa.getAsDouble(), pb.getAsDouble()) == 0;
            }
            if (pa.isBoolean() && pb.isBoolean()) {
                return pa.getAsBoolean() == pb.getAsBoolean();
            }
            if (pa.isString() && pb.isString()) {
                return pa.getAsString().equals(pb.getAsString());
            }
            return false;
        }
        if (a.isJsonArray() && b.isJsonArray()) {
            JsonArray aa = a.getAsJsonArray();
            JsonArray ba = b.getAsJsonArray();
            if (aa.size() != ba.size()) {
                return false;
            }
            for (int i = 0; i < aa.size(); i++) {
                if (!sameValue(aa.get(i), ba.get(i))) {
                    return false;
                }
            }
            return true;
        }
        if (a.isJsonNull() && b.isJsonNull()) {
            return true;
        }
        return a.equals(b);
    }

    private static String prettyPath(String path) {
        if (path == null || path.isEmpty()) {
            return "内容";
        }
        return path.startsWith("settings.") ? path.substring("settings.".length()) : path;
    }

}
