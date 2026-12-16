package com.archforge.jrun;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.gradle.api.InvalidUserDataException;
import org.tomlj.Toml;
import org.tomlj.TomlArray;
import org.tomlj.TomlParseError;
import org.tomlj.TomlParseResult;
import org.tomlj.TomlPosition;
import org.tomlj.TomlTable;

/** Reads and validates the single build-root jrun.toml. Missing files mean empty configuration. */
final class JrunTomlParser {

    private static final Set<String> PROJECT_KEYS = Set.of(
            "main", "scripts", "task-prefix", "generate-intellij-runs", "launchers");
    private static final Set<String> ROOT_KEYS = Set.of(
            "main", "scripts", "task-prefix", "generate-intellij-runs", "launchers", "modules");
    private static final Set<String> SCRIPT_KEYS = Set.of("target", "args", "depends-on");
    private static final Set<String> LAUNCHERS = Set.of("bash", "cmd");

    private JrunTomlParser() {
    }

    static JrunConfig read(Path file) throws IOException {
        if (!Files.exists(file)) {
            return JrunConfig.empty();
        }
        TomlParseResult parsed = Toml.parse(file);
        if (parsed.hasErrors()) {
            StringBuilder message = new StringBuilder("Invalid TOML in ").append(file).append(':');
            for (TomlParseError error : parsed.errors()) {
                TomlPosition position = error.position();
                message.append('\n').append(file);
                if (position != null) {
                    message.append(':').append(position.line()).append(':').append(position.column());
                }
                message.append(' ').append(error.getMessage());
            }
            throw new InvalidUserDataException(message.toString());
        }

        validateKeys(file, parsed, ROOT_KEYS, "root");
        JrunConfig.ProjectConfig root = projectConfig(file, parsed, "root");

        Map<String, JrunConfig.ProjectConfig> modules = new LinkedHashMap<>();
        Object modulesValue = get(parsed, "modules");
        if (modulesValue != null) {
            if (!(modulesValue instanceof TomlTable modulesTable)) {
                throw error(file, parsed, "modules", "must be a TOML table");
            }
            for (String key : modulesTable.keySet()) {
                Object value = get(modulesTable, key);
                if (!(value instanceof TomlTable moduleTable)) {
                    throw error(file, modulesTable, key, "module '" + key + "' must be a TOML table");
                }
                validateKeys(file, moduleTable, PROJECT_KEYS, "module '" + key + "'");
                modules.put(key, projectConfig(file, moduleTable, "module '" + key + "'"));
            }
        }
        return new JrunConfig(root, modules);
    }

    private static JrunConfig.ProjectConfig projectConfig(Path file, TomlTable table, String context) {
        String main = string(file, table, "main", "", context);
        String taskPrefix = string(file, table, "task-prefix", "jrun", context);
        boolean generateIdea = bool(file, table, "generate-intellij-runs", true, context);
        List<String> launchers = stringArray(file, table, "launchers", context);
        for (String launcher : launchers) {
            if (!LAUNCHERS.contains(launcher)) {
                throw error(file, table, "launchers",
                        "unsupported launcher '" + launcher + "' in " + context + "; use bash or cmd");
            }
        }

        Map<String, String> legacy = new LinkedHashMap<>();
        Map<String, ScriptResolver.Spec> specs = new LinkedHashMap<>();
        Object scriptsValue = get(table, "scripts");
        if (scriptsValue != null) {
            if (!(scriptsValue instanceof TomlTable scripts)) {
                throw error(file, table, "scripts", "scripts in " + context + " must be a TOML table");
            }
            for (String name : scripts.keySet()) {
                Object value = get(scripts, name);
                if (value instanceof String string) {
                    legacy.put(name, string);
                } else if (value instanceof TomlTable scriptTable) {
                    specs.put(name, scriptSpec(file, scriptTable, name));
                } else {
                    throw error(file, scripts, name,
                            "script '" + name + "' must be a string or table in " + context);
                }
            }
        }
        return new JrunConfig.ProjectConfig(main, legacy, specs, taskPrefix, generateIdea, launchers);
    }

    private static ScriptResolver.Spec scriptSpec(Path file, TomlTable table, String name) {
        validateKeys(file, table, SCRIPT_KEYS, "script '" + name + "'");
        String target = string(file, table, "target", "", "script '" + name + "'");
        if (target.isBlank()) {
            throw error(file, table, "target", "script '" + name + "' requires a non-empty target");
        }
        return new ScriptResolver.Spec(target,
                stringArray(file, table, "args", "script '" + name + "'"),
                stringArray(file, table, "depends-on", "script '" + name + "'"));
    }

    private static Object get(TomlTable table, String key) {
        // keySet() returns literal keys; get(String) treats dots/colons as dotted-key syntax.
        return table.get(List.of(key));
    }

    private static void validateKeys(Path file, TomlTable table, Set<String> allowed, String context) {
        for (String key : table.keySet()) {
            if (!allowed.contains(key)) {
                throw error(file, table, key, "unknown key '" + key + "' in " + context);
            }
        }
    }

    private static String string(Path file, TomlTable table, String key, String defaultValue, String context) {
        Object value = get(table, key);
        if (value == null) {
            return defaultValue;
        }
        if (!(value instanceof String string)) {
            throw error(file, table, key, key + " in " + context + " must be a string");
        }
        return string;
    }

    private static boolean bool(Path file, TomlTable table, String key, boolean defaultValue, String context) {
        Object value = get(table, key);
        if (value == null) {
            return defaultValue;
        }
        if (!(value instanceof Boolean bool)) {
            throw error(file, table, key, key + " in " + context + " must be a boolean");
        }
        return bool;
    }

    private static List<String> stringArray(Path file, TomlTable table, String key, String context) {
        Object value = get(table, key);
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof TomlArray array)) {
            throw error(file, table, key, key + " in " + context + " must be an array of strings");
        }
        List<String> out = new ArrayList<>();
        for (Object item : array.toList()) {
            if (!(item instanceof String string)) {
                throw error(file, table, key, key + " in " + context + " must contain only strings");
            }
            out.add(string);
        }
        return List.copyOf(out);
    }

    private static InvalidUserDataException error(Path file, TomlTable table, String key, String message) {
        TomlPosition position = table.inputPositionOf(List.of(key));
        String location = String.valueOf(file);
        if (position != null) {
            location += ":" + position.line() + ":" + position.column();
        }
        return new InvalidUserDataException(location + " " + message);
    }
}
