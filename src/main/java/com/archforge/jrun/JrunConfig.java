package com.archforge.jrun;

import java.util.List;
import java.util.Map;

/** Parsed build-root jrun.toml: top-level config plus per-Gradle-project module config. */
final class JrunConfig {

    static final String FILE_NAME = "jrun.toml";

    /** Configuration applying to one Gradle project. Empty/absent values keep the plugin defaults. */
    record ProjectConfig(String main, Map<String, String> scripts,
                         Map<String, ScriptResolver.Spec> scriptSpecs,
                         String taskPrefix, boolean generateIntellijRuns, List<String> launchers) {
        ProjectConfig {
            scripts = Map.copyOf(scripts);
            scriptSpecs = Map.copyOf(scriptSpecs);
            launchers = List.copyOf(launchers);
        }

        static ProjectConfig empty() {
            return new ProjectConfig("", Map.of(), Map.of(), "jrun", true, List.of());
        }
    }

    private final ProjectConfig root;
    private final Map<String, ProjectConfig> modules;

    JrunConfig(ProjectConfig root, Map<String, ProjectConfig> modules) {
        this.root = root;
        this.modules = Map.copyOf(modules);
    }

    static JrunConfig empty() {
        return new JrunConfig(ProjectConfig.empty(), Map.of());
    }

    ProjectConfig root() {
        return root;
    }

    /** Module key without the leading colon, for example app or services:api. */
    ProjectConfig module(String key) {
        return modules.getOrDefault(key, ProjectConfig.empty());
    }

    /** Gradle path such as ':' or ':services:api'. */
    ProjectConfig forGradlePath(String path) {
        if (path == null || path.equals(":")) {
            return root;
        }
        return module(path.startsWith(":") ? path.substring(1) : path);
    }
}
