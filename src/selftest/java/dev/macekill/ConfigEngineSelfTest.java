package dev.macekill;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.macekill.api.ConfigEngine;
import dev.macekill.api.ConfigException;
import dev.macekill.api.ConfigIo;
import dev.macekill.api.ConfigModule;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure-JVM tests for the deep ConfigEngine (plan preview, selective apply, rollback, auto backup,
 * schema migration, file names, rename/delete, summaries). Runs against a temporary directory,
 * no Minecraft or Fabric classes involved.
 */
public final class ConfigEngineSelfTest {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static int passed;

    private ConfigEngineSelfTest() {
    }

    public static void run() {
        Path dir = null;
        try {
            dir = Files.createTempDirectory("mace-config-selftest-");
            namingRules();
            saveInspectPlanAndApply(dir.resolve("basic"));
            selectiveApplyAndAllBundle(dir.resolve("selective"));
            rollbackOnFailure(dir.resolve("rollback"));
            schemaMigrationAndFutureVersion(dir.resolve("schema"));
            unknownAndCorruptFiles(dir.resolve("bad"));
            renameDeleteAndUnknownModule(dir.resolve("manage"));
            System.out.println("CONFIG SELFTEST PASS (" + passed + " checks)");
        } catch (Exception exception) {
            throw new RuntimeException("CONFIG SELFTEST FAILED", exception);
        } finally {
            deleteRecursively(dir);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError("FAIL: " + message);
        }
        passed++;
    }

    private static void checkEquals(Object expected, Object actual, String message) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("FAIL: " + message + " expected=" + expected + " actual=" + actual);
        }
        passed++;
    }

    private static void expectConfigError(Runnable action, String contains, String label) {
        try {
            action.run();
        } catch (ConfigException exception) {
            check(exception.getMessage() != null && exception.getMessage().contains(contains),
                    label + " message=" + exception.getMessage());
            return;
        }
        throw new AssertionError("FAIL: expected ConfigException for " + label);
    }

    private static void namingRules() {
        checkEquals("foo.json", ConfigEngine.normalizeName(" foo "), "trim + append json");
        checkEquals("bar.json", ConfigEngine.normalizeName("bar.json"), "keep json suffix");
        expectConfigError(() -> ConfigEngine.normalizeName(""), "不能为空", "empty name");
        expectConfigError(() -> ConfigEngine.normalizeName("a/b"), "非法字符", "path separator");
        expectConfigError(() -> ConfigEngine.normalizeName(".."), "无效", "dot dot");
        expectConfigError(() -> ConfigEngine.normalizeName("CON"), "保留名", "reserved CON");
        expectConfigError(() -> ConfigEngine.normalizeName("con.json"), "保留名", "reserved con.json");
        expectConfigError(() -> ConfigEngine.normalizeName("foo."), "句点", "trailing dot");
        expectConfigError(() -> ConfigEngine.normalizeName("x".repeat(70)), "过长", "too long");
        check(ConfigEngine.isAllowedNameChar('a') && ConfigEngine.isAllowedNameChar('中'),
                "letters and Chinese allowed");
        check(!ConfigEngine.isAllowedNameChar(':') && !ConfigEngine.isAllowedNameChar('*'),
                "illegal characters rejected");
    }

    private static void saveInspectPlanAndApply(Path dir) throws IOException {
        TestModule a = new TestModule("a", "Alpha", 1);
        a.set("g", "x", 1);
        a.set("g", "enabled", true);
        TestModule b = new TestModule("b", "Beta", 1);
        b.set("g", "y", 2);
        ConfigEngine engine = new ConfigEngine(dir, List.of(a, b));

        String saved = engine.saveModule("a", "profile");
        check(saved.contains("Alpha") && saved.contains("profile.json"), "save module message: " + saved);
        check(Files.isRegularFile(engine.directory().resolve("profile.json")), "module file exists");

        List<ConfigEngine.ConfigFileInfo> files = engine.listFiles();
        checkEquals(1, files.size(), "one file listed");
        ConfigEngine.ConfigFileInfo info = files.get(0);
        check(info.isModule(), "marked as module file");
        checkEquals("Alpha", info.displayName(), "module display name from registry");
        checkEquals(2, info.entries(), "entries count excludes schemaVersion");
        check(info.summary().contains("Alpha") && info.summary().contains("2 项"), "summary: " + info.summary());

        // Change live state, preview the diff, then apply back.
        a.set("g", "x", 3);
        ConfigEngine.Plan plan = engine.plan("profile");
        check(plan.isModule(), "plan is module kind");
        checkEquals("a", plan.moduleId(), "plan module id");
        checkEquals(1, plan.modules().size(), "plan has one module");
        ConfigEngine.ModulePlan mp = plan.modules().get(0);
        check(mp.selectable(), "module selectable");
        checkEquals(1, mp.changes(), "one changed setting");
        checkEquals(List.of("g.x"), mp.changedKeys(), "changed key path");
        checkEquals(2, mp.entries(), "entries preview");
        check(!mp.migrated(), "schema 1 needs no migration");

        ConfigEngine.ApplyResult result = engine.applyPlan("profile", Set.of("a"));
        checkEquals(1, a.get("g", "x"), "x restored by apply");
        checkEquals(Boolean.TRUE, a.get("g", "enabled"), "enabled retained");
        checkEquals(2, result.entries(), "applied entries");
        checkEquals(List.of("Alpha"), result.appliedModules(), "applied module names");
        check(result.message().contains("已自动备份"), "message mentions backup: " + result.message());
        check(result.backupFile().startsWith("_backup/before-load-"), "backup path: " + result.backupFile());
        Path backup = engine.directory().resolve(result.backupFile());
        check(Files.isRegularFile(backup), "backup file exists");
        JsonObject backupRoot = JsonParser.parseString(Files.readString(backup, StandardCharsets.UTF_8)).getAsJsonObject();
        checkEquals(ConfigEngine.ALL_FILE_FORMAT, backupRoot.get("format").getAsString(), "backup is all format");
        JsonObject backupA = backupRoot.getAsJsonObject("modules").getAsJsonObject("a");
        checkEquals(3, backupA.getAsJsonObject("settings").getAsJsonObject("g").get("x").getAsInt(),
                "backup captured pre-apply value 3");

        requireConfigError(() -> engine.applyPlan("profile", Set.of()), "没有勾选", "empty selection rejected");
        requireConfigError(() -> engine.applyPlan("profile", Set.of("ghost")), "没有请求加载", "unknown selection rejected");
    }

    private static void selectiveApplyAndAllBundle(Path dir) {
        TestModule a = new TestModule("a", "Alpha", 1);
        a.set("g", "x", 10);
        TestModule b = new TestModule("b", "Beta", 1);
        b.set("g", "y", 20);
        ConfigEngine engine = new ConfigEngine(dir, List.of(a, b));

        String saved = engine.saveAll("all");
        check(saved.contains("2 个模块") && saved.contains("Alpha") && saved.contains("Beta"),
                "save all message: " + saved);
        List<ConfigEngine.ConfigFileInfo> files = engine.listFiles();
        checkEquals(1, files.size(), "all file listed");
        ConfigEngine.ConfigFileInfo info = files.get(0);
        check(info.isAll(), "marked as all file");
        checkEquals(List.of("Alpha", "Beta"), info.moduleNames(), "all file module names");
        checkEquals(2, info.entries(), "all file entries");
        check(info.summary().contains("全体") && info.summary().contains("2 个模块"), "all summary: " + info.summary());

        a.set("g", "x", 99);
        b.set("g", "y", 88);
        ConfigEngine.Plan plan = engine.plan("all");
        checkEquals(2, plan.modules().size(), "plan lists both modules");
        checkEquals(1, plan.modules().get(0).changes(), "a change count");
        checkEquals(1, plan.modules().get(1).changes(), "b change count");

        engine.applyPlan("all", Set.of("b"));
        checkEquals(99, a.get("g", "x"), "unselected module untouched");
        checkEquals(20, b.get("g", "y"), "selected module restored");

        engine.applyPlan("all", null);
        checkEquals(10, a.get("g", "x"), "null selection applies every loadable module");
        String fromAll = engine.loadModule("a", "all");
        check(fromAll.contains("已从全体配置") && fromAll.contains("Alpha"), "load module from all: " + fromAll);
    }

    private static void rollbackOnFailure(Path dir) {
        TestModule a = new TestModule("a", "Alpha", 1);
        a.set("g", "x", 5);
        FailingModule c = new FailingModule("c", "Broken");
        c.set("g", "y", 5);
        ConfigEngine engine = new ConfigEngine(dir, List.of(a, c));
        engine.saveAll("snap");

        a.set("g", "x", 77);
        c.set("g", "y", 99);
        c.failImport = true;
        expectConfigError(() -> engine.applyPlan("snap", List.of("a", "c")), "已回滚", "rollback message");
        checkEquals(77, a.get("g", "x"), "earlier module rolled back to pre-apply value");
        checkEquals(99, c.get("g", "y"), "failing module unchanged");
    }

    private static void schemaMigrationAndFutureVersion(Path dir) throws IOException {
        LegacyModule d = new LegacyModule("d", "Delta");
        d.set("general", "v", 10);
        ConfigEngine engine = new ConfigEngine(dir, List.of(d));

        String legacy = "{\n"
                + "  \"format\": \"mace-module\",\n"
                + "  \"version\": 1,\n"
                + "  \"module\": \"d\",\n"
                + "  \"name\": \"Delta\",\n"
                + "  \"content\": {\n"
                + "    \"legacyValue\": 42,\n"
                + "    \"schemaVersion\": 1\n"
                + "  }\n"
                + "}";
        ConfigIo.writeString(engine.directory().resolve("legacy.json"), legacy);
        ConfigEngine.Plan plan = engine.plan("legacy");
        ConfigEngine.ModulePlan mp = plan.modules().get(0);
        check(mp.selectable(), "legacy preview selectable: " + mp.error());
        check(mp.migrated(), "migrated flag set");
        checkEquals(1, mp.schemaVersion(), "source schema version");
        checkEquals(2, mp.currentSchemaVersion(), "current schema version");
        checkEquals(1, mp.changes(), "one migrated value changes");
        checkEquals(List.of("general.v"), mp.changedKeys(), "migrated changed key path");

        engine.applyPlan("legacy", Set.of("d"));
        checkEquals(42, d.get("general", "v"), "migrated value applied");

        String future = "{\n"
                + "  \"format\": \"mace-module\",\n"
                + "  \"version\": 1,\n"
                + "  \"module\": \"d\",\n"
                + "  \"content\": {\"schemaVersion\": 99, \"settings\": {\"general\": {\"v\": 1}}}\n"
                + "}";
        ConfigIo.writeString(engine.directory().resolve("future.json"), future);
        ConfigEngine.ModulePlan futurePlan = engine.plan("future").modules().get(0);
        check(!futurePlan.selectable(), "future schema not selectable");
        check(futurePlan.error().contains("高于"), "future schema error: " + futurePlan.error());
        expectConfigError(() -> engine.applyPlan("future", Set.of("d")), "无法加载", "future schema rejected on apply");
    }

    private static void unknownAndCorruptFiles(Path dir) throws IOException {
        TestModule a = new TestModule("a", "Alpha", 1);
        a.set("g", "x", 1);
        ConfigEngine engine = new ConfigEngine(dir, List.of(a));
        Path root = engine.directory();
        Files.writeString(root.resolve("bad.json"), "not json", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("weird.json"), "{\"format\":\"weird\",\"version\":1}", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("nosettings.json"),
                "{\"format\":\"mace-module\",\"version\":1,\"module\":\"a\",\"content\":{}}",
                StandardCharsets.UTF_8);
        Files.writeString(root.resolve("allbad.json"),
                "{\"format\":\"mace-all\",\"version\":1,\"modules\":{\"a\":{}}}",
                StandardCharsets.UTF_8);
        Files.writeString(root.resolve("newver.json"),
                "{\"format\":\"mace-module\",\"version\":99,\"module\":\"a\",\"content\":{}}",
                StandardCharsets.UTF_8);

        List<ConfigEngine.ConfigFileInfo> files = engine.listFiles();
        Map<String, ConfigEngine.ConfigFileInfo> byName = new LinkedHashMap<>();
        for (ConfigEngine.ConfigFileInfo info : files) {
            byName.put(info.fileName(), info);
        }
        check(byName.get("bad.json").summary().contains("无法识别"), "corrupt file summary");
        check(byName.get("weird.json").summary().contains("无法识别"), "weird format summary");
        check(byName.get("nosettings.json").isModule(), "nosettings still module file");
        check(byName.get("allbad.json").isAll(), "allbad is all file");
        check(byName.get("newver.json").summary().contains("无法识别"), "too-new file marked unrecognised");
        expectConfigError(() -> engine.plan("bad.json"), "读取配置失败", "corrupt file read error");
        expectConfigError(() -> engine.plan("weird.json"), "无法识别", "weird format error");
        ConfigEngine.ModulePlan badSettings = engine.plan("nosettings.json").modules().get(0);
        check(!badSettings.selectable() && badSettings.error().contains("settings"), "missing settings preview error");
        expectConfigError(() -> engine.loadAll("allbad.json"), "没有可加载", "allbad cannot load");
        expectConfigError(() -> engine.plan("newver.json"), "高于当前支持", "too-new format version rejected");
    }

    private static void renameDeleteAndUnknownModule(Path dir) throws IOException {
        TestModule a = new TestModule("a", "Alpha", 1);
        a.set("g", "x", 1);
        ConfigEngine engine = new ConfigEngine(dir, List.of(a));
        engine.saveModule("a", "one");
        check(engine.exists("one"), "exists normalises name");
        engine.rename("one", "two");
        check(!engine.exists("one") && engine.exists("two"), "rename moves file");
        checkEquals("文件名未变化：two.json", engine.rename("two", "two"), "rename same name is a no-op message");
        expectConfigError(() -> engine.rename("missing", "other"), "找不到", "rename missing");
        engine.saveModule("a", "existing");
        expectConfigError(() -> engine.rename("two", "existing"), "已存在", "rename onto existing");

        // All bundle containing an uninstalled module + a malformed installed section.
        String all = "{\n"
                + "  \"format\": \"mace-all\",\n"
                + "  \"version\": 1,\n"
                + "  \"modules\": {\n"
                + "    \"a\": {\"settings\": {\"g\": {\"x\": 7}}},\n"
                + "    \"ghost\": {\"anything\": 1}\n"
                + "  }\n"
                + "}";
        Files.writeString(engine.directory().resolve("mixed.json"), all, StandardCharsets.UTF_8);
        ConfigEngine.Plan plan = engine.plan("mixed");
        checkEquals(2, plan.modules().size(), "installed + uninstalled listed");
        checkEquals("ghost", plan.modules().get(1).moduleId(), "unknown module listed after registered");
        check(!plan.modules().get(1).selectable(), "unknown module not selectable");
        check(plan.modules().get(1).error().contains("未安装"), "unknown module message");
        ConfigEngine.ApplyResult result = engine.applyPlan("mixed", Set.of("a"));
        checkEquals(7, a.get("g", "x"), "installed module applied");
        check(result.message().contains("Alpha"), "apply message: " + result.message());
        String loaded = engine.loadAll("mixed");
        check(loaded.contains("跳过") && loaded.contains("ghost"), "loadAll reports skipped unknown: " + loaded);

        engine.delete("existing");
        check(!engine.exists("existing"), "delete removes file");
        expectConfigError(() -> engine.delete("existing"), "找不到", "delete missing");
    }

    private static void requireConfigError(Runnable action, String contains, String label) {
        expectConfigError(action, contains, label);
    }

    private static void deleteRecursively(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (var stream = Files.walk(dir)) {
            List<Path> paths = new ArrayList<>(stream.toList());
            paths.sort((left, right) -> right.getNameCount() - left.getNameCount());
            for (Path path : paths) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                }
            }
        } catch (IOException ignored) {
        }
    }

    /** Test module storing {@code content.settings.<group>.<key>} values. */
    private static class TestModule implements ConfigModule {
        final String id;
        final String name;
        final int schema;
        final JsonObject state = new JsonObject();
        volatile boolean failImport;

        TestModule(String id, String name, int schema) {
            this.id = id;
            this.name = name;
            this.schema = schema;
            state.add("settings", new JsonObject());
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public String displayName() {
            return name;
        }

        @Override
        public int schemaVersion() {
            return schema;
        }

        @Override
        public void validateContent(JsonObject content) {
            if (!content.has("settings") || !content.get("settings").isJsonObject()) {
                throw new IllegalArgumentException("配置缺少 settings 对象");
            }
        }

        @Override
        public JsonObject exportContent() {
            return state.deepCopy();
        }

        @Override
        public int importContent(JsonObject content) {
            if (failImport) {
                throw new IllegalStateException("simulated import failure for " + id);
            }
            state.entrySet().clear();
            for (Map.Entry<String, com.google.gson.JsonElement> entry : content.entrySet()) {
                state.add(entry.getKey(), entry.getValue().deepCopy());
            }
            return 1;
        }

        void set(String group, String key, Object value) {
            JsonObject settings = state.getAsJsonObject("settings");
            JsonObject g = settings.has(group) && settings.get(group).isJsonObject()
                    ? settings.getAsJsonObject(group) : new JsonObject();
            settings.add(group, g);
            if (value instanceof Boolean b) {
                g.addProperty(key, b);
            } else if (value instanceof Number n) {
                g.addProperty(key, n);
            } else {
                g.addProperty(key, String.valueOf(value));
            }
        }

        Object get(String group, String key) {
            JsonObject g = state.getAsJsonObject("settings").getAsJsonObject(group);
            var value = g.get(key);
            if (value.getAsJsonPrimitive().isBoolean()) {
                return value.getAsBoolean();
            }
            return value.getAsInt();
        }
    }

    /** A module whose import fails on demand, still validating like a tab module. */
    private static final class FailingModule extends TestModule {
        FailingModule(String id, String name) {
            super(id, name, 1);
        }
    }

    /** Schema v2 module migrating a legacy top-level value into {@code settings.general.v}. */
    private static final class LegacyModule extends TestModule {
        LegacyModule(String id, String name) {
            super(id, name, 2);
        }

        @Override
        public void migrate(JsonObject content, int fromVersion) {
            if (fromVersion < 2 && content.has("legacyValue")) {
                JsonObject settings = content.has("settings") && content.get("settings").isJsonObject()
                        ? content.getAsJsonObject("settings") : new JsonObject();
                JsonObject general = new JsonObject();
                general.add("v", content.get("legacyValue"));
                settings.add("general", general);
                content.add("settings", settings);
                content.remove("legacyValue");
            }
        }
    }

}
