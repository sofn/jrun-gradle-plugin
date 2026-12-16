# System-only jrun and root `jrun.toml` Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make system-installed `jrun` / `jrun.bat` the normal entry point, replace the Gradle `jrun {}` DSL with build-root `jrun.toml`, and support standard Gradle multi-module layouts without project-local launchers.

**Architecture:** The Gradle plugin parses the root TOML file once in Java and continues writing the existing `build/jrun` runtime metadata. The system launcher re-enters itself with an internal project-directory environment variable, so bash/CMD keep the fast metadata-driven path without parsing TOML or requiring generated project launchers.

**Tech Stack:** Java 17, Gradle plugin API, `org.tomlj:tomlj:1.1.1`, bash 3.2+, Windows CMD batch, JUnit 5, Gradle TestKit.

Reference spec: `docs/superpowers/specs/2026-12-16-system-only-jrun-toml-design.md`

---

## File structure

### New production files

- `src/main/java/com/archforge/jrun/JrunConfig.java` — immutable root/module configuration model.
- `src/main/java/com/archforge/jrun/JrunTomlParser.java` — TOML parsing and schema validation.

### Modified production files

- `build.gradle.kts` — add the explicit TOML parser dependency.
- `src/main/java/com/archforge/jrun/JrunPlugin.java` — read root config, remove extension DSL wiring, write module maps even for container roots.
- `src/main/java/com/archforge/jrun/RuntimeMetadataWriter.java` — take `JrunConfig.ProjectConfig` instead of `JrunExtension`.
- `src/main/java/com/archforge/jrun/IdeaConfigGenerator.java` — take a boolean/config value instead of `JrunExtension`.
- `src/main/java/com/archforge/jrun/LauncherGenerator.java` — generate launchers only when explicitly configured; never delete `jrun` / `jrun.bat`.
- `src/main/java/com/archforge/jrun/InputsFingerprint.java` — include `jrun.toml` in build inputs.
- `src/main/resources/jrun/jrun.sh` — system-launcher re-entry, automatic config creation, container-root `-m`, module dispatch without module launchers.
- `src/main/resources/jrun/jrun.bat` — same behavior for CMD.
- `src/main/kotlin/com/archforge/jrun/JrunMain.kt` — update migration/error text only.

### Deleted production files

- `src/main/java/com/archforge/jrun/JrunExtension.java`
- `src/main/java/com/archforge/jrun/JrunScript.java`
- `src/main/kotlin/com/archforge/jrun/JrunScriptDsl.kt`

### Tests and documentation

- Create `src/test/java/com/archforge/jrun/JrunTomlParserTest.java`.
- Modify `src/test/java/com/archforge/jrun/AbstractJrunTest.java` so normal launcher tests use a system-installed launcher copy.
- Migrate launcher/plugin/bat tests from `jrun {}` text blocks to `jrun.toml` fixtures.
- Delete `src/test/java/com/archforge/jrun/JrunScriptsDslFunctionalTest.java` because the DSL it tests is removed.
- Update `README.md`, `README.zh-CN.md`, `docs/comparison*.md`; add `docs/usage.md` and `docs/usage.zh-CN.md`.
- Update all `../jrun-test/*` examples from `jrun {}` to root `jrun.toml`.

---

## Task 1: TOML configuration model and parser

**Files:**
- Modify: `build.gradle.kts`
- Create: `src/main/java/com/archforge/jrun/JrunConfig.java`
- Create: `src/main/java/com/archforge/jrun/JrunTomlParser.java`
- Test: `src/test/java/com/archforge/jrun/JrunTomlParserTest.java`

- [ ] **Step 1: Add the TOML dependency**

In `build.gradle.kts`, add this line at the top of the existing `dependencies` block, before test dependencies:

```kotlin
implementation("org.tomlj:tomlj:1.1.1")
```

Do not use Gradle's internal `tomlj` jar; the plugin artifact must declare its own dependency.

- [ ] **Step 2: Write the failing parser tests**

Create `src/test/java/com/archforge/jrun/JrunTomlParserTest.java`:

```java
package com.archforge.jrun;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.gradle.api.InvalidUserDataException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JrunTomlParserTest {

    @TempDir
    Path dir;

    private JrunConfig parse(String content) throws IOException {
        Path file = dir.resolve("jrun.toml");
        Files.writeString(file, content);
        return JrunTomlParser.read(file);
    }

    @Test
    void missingFileIsAnEmptyConfiguration() throws IOException {
        JrunConfig config = JrunTomlParser.read(dir.resolve("missing.toml"));

        assertEquals("", config.root().main());
        assertEquals("jrun", config.root().taskPrefix());
        assertTrue(config.root().generateIntellijRuns());
        assertTrue(config.root().scripts().isEmpty());
    }

    @Test
    void parsesRootAndModuleConfiguration() throws IOException {
        JrunConfig config = parse("""
                main = "Root"
                task-prefix = ""
                generate-intellij-runs = false
                launchers = ["bash", "cmd"]

                [scripts]
                dev = "Root --flag"

                [modules.app]
                main = "com.example.app.App"

                [modules.app.scripts]
                dev = "com.example.app.App"
                """);

        assertEquals("Root", config.root().main());
        assertEquals("", config.root().taskPrefix());
        assertEquals(false, config.root().generateIntellijRuns());
        assertEquals(java.util.List.of("bash", "cmd"), config.root().launchers());
        assertEquals("Root --flag", config.root().scripts().get("dev"));
        assertEquals("com.example.app.App", config.module("app").main());
        assertEquals("com.example.app.App", config.module("app").scripts().get("dev"));
    }

    @Test
    void tableScriptsKeepArrayArgumentsAndDependsOn() throws IOException {
        JrunConfig config = parse("""
                [scripts.gen]
                target = "shell:./gen.sh"

                [scripts.hello]
                target = "Hello.java"
                args = ["hello world", "say \\"hi\\""]
                depends-on = ["gen"]
                """);

        ScriptResolver.Spec hello = config.root().scriptSpecs().get("hello");
        assertEquals("Hello.java", hello.target());
        assertEquals(java.util.List.of("hello world", "say \"hi\""), hello.args());
        assertEquals(java.util.List.of("gen"), hello.dependsOn());
    }

    @Test
    void nestedGradleProjectPathsAreModuleKeys() throws IOException {
        JrunConfig config = parse("""
                [modules."services:api"]
                main = "com.example.api.Api"
                """);

        assertEquals("com.example.api.Api", config.module("services:api").main());
        assertEquals("com.example.api.Api", config.forGradlePath(":services:api").main());
    }

    @Test
    void unknownKeysAndWrongTypesAreRejected() throws IOException {
        InvalidUserDataException unknown = assertThrows(InvalidUserDataException.class,
                () -> parse("unknown-key = true\n"));
        assertTrue(unknown.getMessage().contains("unknown-key"), unknown.getMessage());

        InvalidUserDataException wrongType = assertThrows(InvalidUserDataException.class,
                () -> parse("main = 42\n"));
        assertTrue(wrongType.getMessage().contains("main"), wrongType.getMessage());
    }

    @Test
    void invalidLauncherNamesAreRejected() throws IOException {
        InvalidUserDataException error = assertThrows(InvalidUserDataException.class,
                () -> parse("launchers = [\"powershell\"]\n"));
        assertTrue(error.getMessage().contains("powershell"), error.getMessage());
    }
}
```

- [ ] **Step 3: Run the test and verify it fails**

Run:

```bash
bash gradlew test --tests '*JrunTomlParserTest*' --console=plain
```

Expected: compilation fails because `JrunConfig` and `JrunTomlParser` do not exist.

- [ ] **Step 4: Implement `JrunConfig.java`**

Create `src/main/java/com/archforge/jrun/JrunConfig.java`:

```java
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
```

- [ ] **Step 5: Implement `JrunTomlParser.java`**

Create `src/main/java/com/archforge/jrun/JrunTomlParser.java`:

```java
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
```

Important implementation detail: TOML keys containing `.` or `:` must be read with `table.get(List.of(key))`. Calling `table.get(key)` interprets them as dotted-key syntax and either finds nothing or throws for `services:api`.

- [ ] **Step 6: Run the parser tests**

Run:

```bash
bash gradlew test --tests '*JrunTomlParserTest*' --console=plain
```

Expected: all parser tests pass. If `table.inputPositionOf(List.of(key))` returns null for some keys, keep the key-based message; do not weaken type validation.

- [ ] **Step 7: Commit**

```bash
git add build.gradle.kts src/main/java/com/archforge/jrun/JrunConfig.java \
  src/main/java/com/archforge/jrun/JrunTomlParser.java \
  src/test/java/com/archforge/jrun/JrunTomlParserTest.java
git commit -m "feat: parse root jrun.toml configuration"
```

---

## Task 2: Make the plugin configuration-driven and remove the Gradle DSL

**Files:**
- Modify: `src/main/java/com/archforge/jrun/JrunPlugin.java`
- Modify: `src/main/java/com/archforge/jrun/RuntimeMetadataWriter.java`
- Modify: `src/main/java/com/archforge/jrun/IdeaConfigGenerator.java`
- Modify: `src/main/java/com/archforge/jrun/LauncherGenerator.java`
- Modify: `src/main/kotlin/com/archforge/jrun/JrunMain.kt`
- Delete: `src/main/java/com/archforge/jrun/JrunExtension.java`, `src/main/java/com/archforge/jrun/JrunScript.java`, `src/main/kotlin/com/archforge/jrun/JrunScriptDsl.kt`
- Test: `src/test/java/com/archforge/jrun/JrunPluginFunctionalTest.java`

- [ ] **Step 1: Write failing TestKit tests for the new core behavior**

In `JrunPluginFunctionalTest`, add:

```java
    @Test
    void tomlMainAndScriptsWriteRuntimeMetadata() {
        settings("toml-config");
        minimalBuild();
        write("jrun.toml", """
                main = "com.example.App"

                [scripts]
                dev = "com.example.App"
                hello = "Hello.java"
                """);

        runner("jrunInit").build();

        assertEquals("com.example.App\n", read("build/jrun/default-target.txt"));
        assertTrue(read("build/jrun/scripts.properties").contains("dev=com.example.App"));
        assertTrue(read("build/jrun/scripts.properties").contains("hello=Hello.java"));
    }

    @Test
    void launchersAreNotGeneratedByDefaultAndExistingFilesAreUntouched() throws Exception {
        settings("no-default-launchers");
        minimalBuild();
        write("jrun", "# old launcher\n");
        write("jrun.bat", "@echo off\r\nrem old launcher\r\n");

        runner("help").build();

        assertEquals("# old launcher\n", read("jrun"));
        assertTrue(read("jrun.bat").contains("old launcher"));
    }

    @Test
    void explicitLaunchersAreGeneratedWithoutDeletingOtherOldFiles() {
        settings("explicit-launchers");
        minimalBuild();
        write("jrun.toml", "launchers = [\"bash\"]\n");
        write("jrun.bat", "@echo off\r\nrem keep me\r\n");

        runner("help").build();

        assertTrue(read("jrun").contains("JRUN_VERSION="));
        assertTrue(read("jrun.bat").contains("keep me"));
    }
```

The first test fails before the refactor because `jrun.toml` is ignored. The second currently fails because launchers are generated by default.

- [ ] **Step 2: Run these tests and verify failure**

Run:

```bash
bash gradlew test --tests '*JrunPluginFunctionalTest*' --console=plain
```

Expected: the new tests fail; do not try to make the whole existing class pass yet because old DSL tests will be migrated in this task.

- [ ] **Step 3: Refactor `RuntimeMetadataWriter`**

Change the signature from:

```java
static void write(Project project, JrunExtension extension, List<ScriptResolver.ResolvedScript> scripts)
```

to:

```java
static void write(Project project, JrunConfig.ProjectConfig config,
                  List<ScriptResolver.ResolvedScript> scripts) throws IOException
```

Replace the default-target write with:

```java
FileWrites.writeIfChanged(outDir.resolve("default-target.txt"), config.main() + "\n");
```

No other runtime metadata format changes are in this task.

- [ ] **Step 4: Refactor `IdeaConfigGenerator`**

Change the signature to:

```java
static void generate(Project project, boolean enabled, List<ScriptResolver.ResolvedScript> scripts)
            throws IOException
```

Replace `if (!extension.getGenerateIntellijRuns().get())` with `if (!enabled)`.

- [ ] **Step 5: Refactor `LauncherGenerator`**

Change `generate` to accept explicit launcher names:

```java
static void generate(Project project, List<String> configuredLaunchers) throws IOException {
    Set<String> requested = configuredLaunchers.stream()
            .map(s -> s.toLowerCase(Locale.ROOT).trim())
            .collect(Collectors.toSet());
    if (requested.isEmpty()) {
        Files.deleteIfExists(project.getProjectDir().toPath().resolve("jrun.ps1"));
        Files.deleteIfExists(project.getProjectDir().toPath().resolve("jrun.json"));
        return;
    }

    boolean wantBash = requested.contains("bash");
    boolean wantCmd = requested.contains("cmd");
    Path root = project.getProjectDir().toPath();
    if (wantBash) {
        writeLauncher(project, root.resolve("jrun"), "jrun.sh", false);
    }
    if (wantCmd) {
        writeLauncher(project, root.resolve("jrun.bat"), "jrun.bat", true);
    }
    Files.deleteIfExists(root.resolve("jrun.ps1"));
    Files.deleteIfExists(root.resolve("jrun.json"));
}
```

Rename `writeOrRemove` to `writeLauncher` and remove its delete branch. Do not delete `jrun` or `jrun.bat` in any path. Parser validation rejects PowerShell, so the old PowerShell warning is unnecessary.

- [ ] **Step 6: Rewrite `JrunPlugin.apply` around `JrunConfig`**

Replace extension creation and all extension reads with this structure:

```java
@Override
public void apply(Project project) {
    project.getPluginManager().apply("java");
    warnIfGradleTooOld(project);
    FlatLayoutConfigurer.configureRepositories(project);

    JrunConfig.ProjectConfig config = readConfig(project);
    warnIfModuleHasOwnConfig(project);

    FlatLayoutConfigurer.configure(project);
    AtomicReference<List<ScriptResolver.ResolvedScript>> resolvedScripts = new AtomicReference<>(List.of());
    TaskProvider<Task> initTask = registerInitTask(project, config, resolvedScripts);
    hookStandardTasks(project, initTask);
    project.getTasks().register(ADD_TASK, JrunAddTask.class, task -> {
        task.setGroup(GROUP);
        task.setDescription("Add dependencies to the build script (jrun add)");
        task.getConfiguration().convention("implementation");
        task.getBuildFile().set(project.getBuildFile());
    });
    project.getTasks().register(RESOLVE_TASK, JrunResolveTask.class, task -> {
        task.setGroup(GROUP);
        task.setDescription("Verify that the dependencies of a configuration resolve (jrun add)");
        task.getConfiguration().convention("implementation");
        task.setConfigurations(project.getConfigurations());
    });

    project.afterEvaluate(p -> {
        FlatLayoutConfigurer.configureJvmLanguageSources(p);
        List<ScriptResolver.ResolvedScript> scripts =
                new ScriptResolver(p.getProjectDir().toPath(), config.taskPrefix())
                        .resolve(config.scripts(), config.scriptSpecs());
        resolvedScripts.set(scripts);
        registerScriptTasks(p, scripts);
        try {
            LauncherGenerator.generate(p, config.launchers());
            IdeaConfigGenerator.generate(p, config.generateIntellijRuns(), scripts);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    });

    project.getGradle().projectsEvaluated(gradle -> {
        try {
            LauncherGenerator.writeModulesMap(project.getRootProject());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    });
}

private JrunConfig.ProjectConfig readConfig(Project project) {
    try {
        Path file = project.getRootProject().getProjectDir().toPath().resolve(JrunConfig.FILE_NAME);
        return JrunTomlParser.read(file).forGradlePath(project.getPath());
    } catch (IOException e) {
        throw new UncheckedIOException(e);
    }
}

private void warnIfModuleHasOwnConfig(Project project) {
    if (project != project.getRootProject()
            && project.getProjectDir().toPath().resolve(JrunConfig.FILE_NAME).toFile().isFile()) {
        project.getLogger().warn("[jrun] {} is ignored; only the build-root jrun.toml is read",
                project.getProjectDir().toPath().resolve(JrunConfig.FILE_NAME));
    }
}
```

Add `import java.nio.file.Path;` to `JrunPlugin.java` if it is not already present. Change `registerInitTask` to accept `JrunConfig.ProjectConfig config` and call:

```java
RuntimeMetadataWriter.write(project, config, scripts.get());
```

Register the `projectsEvaluated` hook in every project, not only the root. All hooks write the same deterministic map; `writeIfChanged` makes duplicate writes harmless. This is what supports container roots.

- [ ] **Step 7: Delete the old DSL and update `jrunMain` text**

Delete:

```bash
rm src/main/java/com/archforge/jrun/JrunExtension.java
rm src/main/java/com/archforge/jrun/JrunScript.java
rm src/main/kotlin/com/archforge/jrun/JrunScriptDsl.kt
```

In `src/main/kotlin/com/archforge/jrun/JrunMain.kt`, replace both hints that mention `jrun { script(...) }` with text like:

```text
declare it in jrun.toml, for example:
  [scripts.hello]
  target = "Hello.java"
```

Do not remove `jrunMain(...)` itself.

- [ ] **Step 8: Migrate the test suite away from `jrun {}`**

Add this helper to `AbstractJrunTest`:

```java
    protected void config(String content) {
        write("jrun.toml", content);
    }
```

Use these mechanical migrations in test fixtures:

```text
jrun { mainClass = 'com.example.App' }
→ main = "com.example.App"

jrun { scripts.put('dev', 'com.example.App') }
→ [scripts]
  dev = "com.example.App"

jrun { script('greet', 'Hello') { args '--greeting=hello world' } }
→ [scripts.greet]
  target = "Hello"
  args = ["--greeting=hello world"]

jrun { script('all', 'Hello') { dependsOn 'first' } }
→ [scripts.all]
  target = "Hello"
  depends-on = ["first"]

jrun { taskPrefix = '' }
→ task-prefix = ""

jrun { generateIntellijRuns = false }
→ generate-intellij-runs = false

jrun { launchers = ['bash'] }
→ launchers = ["bash"]
```

Write the TOML using the test helper rather than appending it to `build.gradle`. Remove `JrunScriptsDslFunctionalTest.java` and the top-level `script(...)` DSL tests. Keep `jrunMain(...)` tests, moving `tasks.register<JavaExec>` blocks outside any removed `jrun {}` fixture text.

- [ ] **Step 9: Run compilation and focused tests**

Run:

```bash
bash gradlew compileJava compileTestJava --console=plain
bash gradlew test --tests '*JrunPluginFunctionalTest*' --console=plain
bash gradlew test --tests '*JrunScriptsDslFunctionalTest*' --console=plain 2>/dev/null || true
```

Expected: compilation passes; plugin functional tests pass after fixture migration. The deleted DSL test class must not exist.

- [ ] **Step 10: Commit**

```bash
git add src/main/java src/main/kotlin src/test/java
git commit -m "feat!: replace gradle jrun dsl with jrun.toml"
```

---

## Task 3: Track `jrun.toml` as a runtime-cache input

**Files:**
- Modify: `src/main/java/com/archforge/jrun/InputsFingerprint.java`
- Modify: `src/main/resources/jrun/jrun.sh`
- Modify: `src/main/resources/jrun/jrun.bat` if its input-list logic needs the matching filename
- Test: `src/test/java/com/archforge/jrun/InputsFingerprintTest.java`
- Test: `src/test/java/com/archforge/jrun/JrunLauncherFunctionalTest.java`

- [ ] **Step 1: Write failing tests**

In `InputsFingerprintTest.inputsListProjectFilesThenBuildRootFilesInFixedOrder`, add:

```java
write("jrun.toml", "hello\n");
write("app/jrun.toml", "hello\n");
```

Because module-local TOML files are ignored by the design, the expected manifest includes only the root file as `../jrun.toml`; `app/jrun.toml` is not included even though it exists. The fixed order becomes:

```text
build.gradle.kts
gradle.properties
gradle/libs.versions.toml
../gradle/libs.versions.toml
../jrun.toml
../settings.gradle.kts
```

Adjust exact expectations according to which of these files the test writes. The end-to-end proof that editing the config refreshes the runtime cache is in Task 5, after the system launcher exists.

- [ ] **Step 2: Implement the fingerprint change**

In `InputsFingerprint.BUILD_FILES`, insert `jrun.toml` between `gradle/libs.versions.toml` and `settings.gradle`:

```java
static final List<String> BUILD_FILES = List.of(
        "build.gradle", "build.gradle.kts", "gradle.properties",
        "gradle/libs.versions.toml", "jrun.toml", "settings.gradle", "settings.gradle.kts");
```

Then special-case it in `inputs(...)` so only the build root copy is a cache input:

```java
Path normalizedRoot = rootDir.normalize();
for (Path base : bases) {
    for (String name : BUILD_FILES) {
        if (name.equals("jrun.toml") && !base.equals(normalizedRoot)) {
            continue;
        }
        Path file = base.resolve(name);
        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            files.add(relative(projectDir, file));
        }
    }
}
```

In `src/main/resources/jrun/jrun.sh`, make the launcher array identical and apply the same root-only rule in all three scanning loops:

```bash
BUILD_FILES=(build.gradle build.gradle.kts gradle.properties gradle/libs.versions.toml jrun.toml settings.gradle settings.gradle.kts)
```

For the project-directory loop, skip `jrun.toml` unless `ROOT_DIR == BUILD_ROOT`; for the build-root loop always include it when present; for dependency `input-roots` always skip it. This keeps ignored module-local TOML files from causing meaningless refreshes.

`jrun.bat` rehashes files already listed in `inputs.sha256`; because the system launcher creates root `jrun.toml` before the first successful `jrunInit`, no additional new-file scanning is needed there for this file.

- [ ] **Step 3: Run tests and commit**

```bash
bash gradlew test --tests '*InputsFingerprintTest*' --console=plain
git add src/main/java/com/archforge/jrun/InputsFingerprint.java src/main/resources/jrun/jrun.sh \
  src/test/java/com/archforge/jrun/InputsFingerprintTest.java
git commit -m "fix: invalidate runtime caches when jrun.toml changes"
```

---

## Task 4: Support container-root standard Gradle multi-module builds in module maps

**Files:**
- Modify: `src/main/java/com/archforge/jrun/JrunPlugin.java` (already mostly done in Task 2)
- Test: `src/test/java/com/archforge/jrun/JrunCliFunctionalTest.java`

- [ ] **Step 1: Write the failing container-root test**

Replace or extend the existing module-map test in `JrunCliFunctionalTest`:

```java
    @Test
    void containerRootBuildsGetAModuleMapWithoutApplyingJrunToRoot() {
        write("settings.gradle", "rootProject.name = 'multi'\ninclude 'app', 'tools:cli'\n"
                + "project(':tools:cli').projectDir = file('custom/cli')\n");
        write("app/build.gradle", "plugins { id 'com.archforge.jrun' }\n");
        write("custom/cli/build.gradle", "plugins { id 'com.archforge.jrun' }\n");

        runner("jrunInit").build();

        assertEquals(":app=app\napp=app\n:tools:cli=custom/cli\ncli=custom/cli\n",
                read("build/jrun/modules.properties"));
        assertFalse(exists("jrun"), "the root container must not get a launcher by default");
    }
```

This fails if the module map is written only when the root project applies the plugin.

- [ ] **Step 2: Verify hook behavior**

Confirm `JrunPlugin.apply` registers `projectsEvaluated` unconditionally in every plugin-applied project:

```java
project.getGradle().projectsEvaluated(gradle -> {
    try {
        LauncherGenerator.writeModulesMap(project.getRootProject());
    } catch (IOException e) {
        throw new UncheckedIOException(e);
    }
});
```

If Task 2 left a root-only `if`, remove it. Keep `writeModulesMap` unchanged: it already lists only subprojects applying the plugin and writes paths relative to the root.

- [ ] **Step 3: Run test and commit**

```bash
bash gradlew test --tests '*JrunCliFunctionalTest*' --console=plain
git add src/main/java/com/archforge/jrun/JrunPlugin.java src/test/java/com/archforge/jrun/JrunCliFunctionalTest.java
git commit -m "fix: map modules in container-root gradle builds"
```

---

## Task 5: Re-architect the bash launcher as a system command

**Files:**
- Modify: `src/main/resources/jrun/jrun.sh`
- Modify: `src/test/java/com/archforge/jrun/AbstractJrunTest.java`
- Test: `src/test/java/com/archforge/jrun/JrunLauncherFunctionalTest.java`

- [ ] **Step 1: Move system-launcher helpers into the test base**

In `AbstractJrunTest`, add:

```java
    protected Path systemJrun() {
        Path target = projectDir.resolve("home/.local/bin/jrun");
        try {
            Files.createDirectories(target.getParent());
            Files.writeString(target, LauncherGenerator.render("jrun.sh"), StandardCharsets.UTF_8);
            return target;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Execute the normal user-facing entry point: a system-installed jrun in the project cwd. */
    protected ProcessResult jrun(String... args) {
        return runBash(systemJrun(), projectDir, Map.of(), args);
    }
```

Remove the old project-local `jrun(String...)` implementation. Launcher behavior tests should now exercise the system command path by default. Tests that explicitly validate optional generated launchers may execute `projectDir.resolve("jrun")` directly.

- [ ] **Step 2: Write failing bash end-to-end tests**

Add these tests to `JrunLauncherFunctionalTest`:

```java
    @Test
    void globalLauncherRunsAProjectWithoutAnyProjectLocalLauncher() {
        helloProject("");
        assertFalse(exists("jrun"), "the plugin must not generate a root launcher by default");
        fakeGradlew("exit 1\n");

        ProcessResult r = jrun("Hello");

        assertEquals(0, r.exitCode(), r.output());
        assertTrue(r.output().contains("HELLO"), r.output());
        assertEquals("", gradleCalls(), "a cache hit must not start Gradle");
    }

    @Test
    void firstGlobalRunCreatesTheMinimalRootToml() {
        settings("auto-config");
        minimalBuild();
        write("main/Hello.java",
                "public class Hello { public static void main(String[] a) { System.out.println(\"HELLO\"); } }\n");

        ProcessResult r = jrun("Hello");

        assertEquals(0, r.exitCode(), r.output());
        assertTrue(r.output().contains("HELLO"), r.output());
        assertTrue(read("jrun.toml").contains("main = \"Main\""), read("jrun.toml"));
    }

    @Test
    void dashMWorksFromAContainerRootWithCustomModuleDirs() {
        write("settings.gradle", "rootProject.name = 'multi'\ninclude 'services:app'\n"
                + "project(':services:app').projectDir = file('custom/app')\n");
        write("custom/app/build.gradle", "plugins { id 'com.archforge.jrun' }\n");
        write("custom/app/main/App.java",
                "public class App { public static void main(String[] a) { System.out.println(\"APP_MODULE\"); } }\n");
        config("""
                [modules."services:app".scripts]
                dev = "App"
                """);
        runner("jrunInit").build();

        ProcessResult r = jrun("-m", "services:app", "dev");

        assertEquals(0, r.exitCode(), r.output());
        assertTrue(r.output().contains("APP_MODULE"), r.output());
    }

    @Test
    void directModuleExecutionUsesTheModuleSectionOfRootToml() {
        write("settings.gradle", "rootProject.name = 'multi'\ninclude 'app'\n");
        write("app/build.gradle", "plugins { id 'com.archforge.jrun' }\n");
        write("app/main/Hello.java",
                "public class Hello { public static void main(String[] a) { System.out.println(\"MODULE_DIRECT\"); } }\n");
        config("""
                [modules.app.scripts]
                dev = "Hello"
                """);
        runner("jrunInit").build();

        ProcessResult r = runBash(systemJrun(), projectDir.resolve("app"), Map.of(), "dev");

        assertEquals(0, r.exitCode(), r.output());
        assertTrue(r.output().contains("MODULE_DIRECT"), r.output());
    }

    @Test
    void editingTheRootTomlRefreshesTheCache() {
        helloProject("main = \"Hello\"\n");
        fakeGradlew("exit 0\n");
        write("jrun.toml", read("jrun.toml") + "\n[scripts]\nhello = \"Hello\"\n");

        assertEquals(0, jrun("Hello").exitCode());
        assertTrue(gradleCalls().contains("jrunInit"), "editing jrun.toml must refresh the cache");
    }
```

Before launcher changes, the first two fail because global mode delegates to missing project launchers; the multi-module tests fail because module launchers do not exist.

- [ ] **Step 3: Resolve the launcher path and introduce project/build roots**

At the top of `jrun.sh`, make `SCRIPT_PATH` absolute:

```bash
SCRIPT_PATH="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)/$(basename -- "${BASH_SOURCE[0]}")"
SCRIPT_DIR="$(dirname -- "$SCRIPT_PATH")"
ORIG_PWD="$PWD"
```

Move the existing `build_root` helper above `global_main` and rename it to `find_build_root` to make its role clear:

```bash
find_build_root() {
  local d="$1"
  while :; do
    if [[ -f "$d/settings.gradle.kts" || -f "$d/settings.gradle" ]]; then printf '%s' "$d"; return 0; fi
    if [[ "$d" == "$(dirname -- "$d")" ]]; then break; fi
    d="$(dirname -- "$d")"
  done
  printf '%s' "$1"
}
```

Add a build-or-settings detector for container roots:

```bash
is_gradle_dir() {
  is_project_dir "$1" || [[ -f "$1/settings.gradle" || -f "$1/settings.gradle.kts" ]]
}
```

- [ ] **Step 4: Replace global delegation with self re-entry**

Replace the body of the project-handling branch inside `global_main` with:

```bash
  while :; do
    if is_gradle_dir "$dir"; then
      build_root="$(find_build_root "$dir")"
      exec env JRUN_PROJECT_DIR="$dir" JRUN_BUILD_ROOT="$build_root" bash "$SCRIPT_PATH" "$@"
    fi
    if [[ "$dir" == "$(dirname -- "$dir")" ]]; then break; fi
    dir="$(dirname -- "$dir")"
  done
```

Remove every branch that executes `"$dir/jrun"` or runs Gradle just to generate a project launcher. The system launcher never delegates to project-local launchers.

Replace mode selection with:

```bash
if [[ -n "${JRUN_PROJECT_DIR:-}" ]]; then
  ROOT_DIR="$(cd -- "$JRUN_PROJECT_DIR" && pwd)"
  BUILD_ROOT="$(cd -- "${JRUN_BUILD_ROOT:-$(find_build_root "$ROOT_DIR")}" && pwd)"
elif is_project_dir "$SCRIPT_DIR"; then
  # Compatibility path: an explicitly generated project-local launcher was invoked directly.
  ROOT_DIR="$SCRIPT_DIR"
  BUILD_ROOT="$(find_build_root "$ROOT_DIR")"
else
  global_main "$@"
fi

cd "$ROOT_DIR"
OUT_DIR="build/jrun"
ARGS_DIR="$OUT_DIR/$PLATFORM"
GRADLEW="$(find_gradlew)"
```

Use `BUILD_ROOT` rather than recomputing `build_root` in `inputs_candidates`.

- [ ] **Step 5: Auto-create root `jrun.toml` inside project mode**

Add before the `-m` dispatch:

```bash
uses_jrun_plugin() {
  local f
  for f in \
    "$ROOT_DIR/build.gradle" "$ROOT_DIR/build.gradle.kts" \
    "$BUILD_ROOT/build.gradle" "$BUILD_ROOT/build.gradle.kts" \
    "$BUILD_ROOT/gradle/libs.versions.toml"; do
    if [[ -f "$f" ]] && grep -qs 'com\.archforge\.jrun' "$f"; then return 0; fi
  done
  return 1
}

ensure_root_config() {
  local config="$BUILD_ROOT/jrun.toml" temp
  if [[ -f "$config" ]]; then return 0; fi
  uses_jrun_plugin || return 0
  temp="$config.tmp.$$"
  {
    printf 'main = "Main"\n\n'
    printf '[scripts]\n'
    printf 'dev = "Main"\n'
  } > "$temp"
  mv -- "$temp" "$config"
  echo "→ 已创建 $config" >&2
}

ensure_root_config
```

This intentionally checks the execution module as well as the build root: a container root can have no build file while `app/build.gradle` applies the plugin directly. If detection fails, project mode continues and Gradle's missing-task error remains explicit.

- [ ] **Step 6: Rewrite module dispatch**

Replace `module_dir` and the `-m` case with map-authoritative logic:

```bash
module_dir() {
  local m="$1" mapped="" map_file="$BUILD_ROOT/build/jrun/modules.properties"
  if [[ -f "$map_file" ]]; then
    mapped="$(awk -F= -v k="$m" '$1 == k { sub(/^[^=]*=/, ""); print; exit }' "$map_file")"
  fi
  printf '%s' "$mapped"
}

module_project_dir() {
  local rel="$1"
  if [[ -n "$rel" && -d "$BUILD_ROOT/$rel" ]]; then
    (cd -- "$BUILD_ROOT/$rel" && pwd)
  fi
}
```

In the `-m` case:

```bash
    MODULE_REL="$(module_dir "$2")"
    if [[ -z "$MODULE_REL" ]]; then
      echo "→ 初始化模块映射 (Gradle jrunInit)..." >&2
      if ! (cd -- "$BUILD_ROOT" && gradle_run --quiet --console=plain jrunInit) >&2; then exit 1; fi
      MODULE_REL="$(module_dir "$2")"
    fi
    MODULE_ABS="$(module_project_dir "$MODULE_REL")"
    if [[ -z "$MODULE_ABS" ]]; then
      echo "jrun: 模块 '$2' 不存在或未应用 jrun 插件（见 $BUILD_ROOT/build/jrun/modules.properties）" >&2
      exit 1
    fi
    exec env JRUN_PROJECT_DIR="$MODULE_ABS" JRUN_BUILD_ROOT="$BUILD_ROOT" bash "$SCRIPT_PATH" "${@:3}"
```

Remove the `a:b -> a/b` fallback and every reference to `$MODULE_DIR/jrun`.

- [ ] **Step 7: Make container-root direct execution fail clearly**

Immediately after the `-m` case and before `find_java`, add:

```bash
if ! is_project_dir "$ROOT_DIR"; then
  echo "jrun: 当前构建根只是容器；请使用 jrun -m <模块> <命令>，或进入模块目录执行。" >&2
  exit 1
fi
```

This check must come after `-m` so root-container dispatch still works.

- [ ] **Step 8: Update `jrun init` scaffolding**

In bash `init_project`:

1. delete the lines copying `$SCRIPT_PATH` to `$target/jrun` and chmodding it;
2. write this file instead:

```bash
  cat > "$target/jrun.toml" <<'EOF'
main = "Main"

[scripts]
dev = "Main"
EOF
```

3. remove `jrun { mainClass = "Main" }` from the generated `build.gradle.kts`;
4. update the final instructions to use `jrun`, not `./jrun`.

The build file should end after the empty `dependencies` block.

- [ ] **Step 9: Run the bash tests and syntax check**

```bash
bash -n src/main/resources/jrun/jrun.sh
bash gradlew test --tests '*JrunLauncherFunctionalTest*' --console=plain
```

Expected: all Linux bash launcher tests pass. Iterate on shell quoting rather than weakening tests.

- [ ] **Step 10: Commit**

```bash
git add src/main/resources/jrun/jrun.sh src/test/java/com/archforge/jrun/AbstractJrunTest.java \
  src/test/java/com/archforge/jrun/JrunLauncherFunctionalTest.java
git commit -m "feat!: run projects through the system bash launcher"
```

---

## Task 6: Re-architect the CMD launcher with the same semantics

**Files:**
- Modify: `src/main/resources/jrun/jrun.bat`
- Test: `src/test/java/com/archforge/jrun/JrunBatFunctionalTest.java`

- [ ] **Step 1: Write/adjust failing Windows tests**

Change `JrunBatFunctionalTest.bat` so it executes a system copy rather than requiring `dir/jrun.bat`:

```java
    private Path systemBat() throws IOException {
        Path target = projectDir.resolve("bin/jrun.bat");
        Files.createDirectories(target.getParent());
        Files.writeString(target, LauncherGenerator.render("jrun.bat")
                .replace("\r\n", "\n").replace("\n", "\r\n"), StandardCharsets.UTF_8);
        return target;
    }

    private ProcessResult bat(Path cwd, Map<String, String> env, String... args) {
        Path script;
        try {
            script = systemBat();
        } catch (IOException e) {
            throw new AssertionError(e);
        }
        List<String> command = new ArrayList<>(List.of("cmd", "/c", script.toString()));
        command.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(command).directory(cwd.toFile()).redirectErrorStream(true);
        // existing process-wait logic stays unchanged
    }
```

Mirror the four bash tests from Task 5 with CMD names:

- `globalBatRunsAProjectWithoutAnyProjectLocalLauncher`
- `firstGlobalRunCreatesTheMinimalRootToml`
- `dashMWorksFromAContainerRootWithCustomModuleDirs`
- `directModuleExecutionUsesTheModuleSectionOfRootToml`

These are skipped on Linux but must compile. Do not delete existing coverage.

- [ ] **Step 2: Introduce `PROJECT_DIR` and `BUILD_ROOT` in CMD mode selection**

At the top of `jrun.bat`, replace the direct `SCRIPT_DIR` project check with:

```bat
set "PROJECT_DIR="
if defined JRUN_PROJECT_DIR set "PROJECT_DIR=%JRUN_PROJECT_DIR%"
if not defined PROJECT_DIR if exist "%SCRIPT_DIR%\build.gradle.kts" set "PROJECT_DIR=%SCRIPT_DIR%"
if not defined PROJECT_DIR if exist "%SCRIPT_DIR%\build.gradle" set "PROJECT_DIR=%SCRIPT_DIR%"
if not defined PROJECT_DIR goto global_main

cd /d "%PROJECT_DIR%"
if defined JRUN_BUILD_ROOT (
    set "BUILD_ROOT=%JRUN_BUILD_ROOT%"
) else (
    call :find_build_root "%CD%"
)
```

Add a `find_build_root` subroutine modeled on `find_gradlew`:

```bat
:find_build_root
set "BUILD_ROOT=%~1"
set "BR_DIR=%~1"
:br_loop
if exist "!BR_DIR!\settings.gradle" goto br_found
if exist "!BR_DIR!\settings.gradle.kts" goto br_found
for %%I in ("!BR_DIR!\..") do set "BR_PARENT=%%~fI"
if /i "!BR_PARENT!"=="!BR_DIR!" exit /b 0
set "BR_DIR=!BR_PARENT!"
goto br_loop
:br_found
set "BUILD_ROOT=!BR_DIR!"
exit /b 0
```

- [ ] **Step 3: Auto-create `jrun.toml` in CMD project mode**

Add a subroutine and call it before argument parsing:

```bat
call :ensure_root_config
```

Implementation:

```bat
:ensure_root_config
if exist "!BUILD_ROOT!\jrun.toml" exit /b 0
set "USES_JRUN="
if exist "!PROJECT_DIR!\build.gradle" findstr /c:"com.archforge.jrun" "!PROJECT_DIR!\build.gradle" >nul 2>&1 && set "USES_JRUN=1"
if exist "!PROJECT_DIR!\build.gradle.kts" findstr /c:"com.archforge.jrun" "!PROJECT_DIR!\build.gradle.kts" >nul 2>&1 && set "USES_JRUN=1"
if exist "!BUILD_ROOT!\build.gradle" findstr /c:"com.archforge.jrun" "!BUILD_ROOT!\build.gradle" >nul 2>&1 && set "USES_JRUN=1"
if exist "!BUILD_ROOT!\build.gradle.kts" findstr /c:"com.archforge.jrun" "!BUILD_ROOT!\build.gradle.kts" >nul 2>&1 && set "USES_JRUN=1"
if exist "!BUILD_ROOT!\gradle\libs.versions.toml" findstr /c:"com.archforge.jrun" "!BUILD_ROOT!\gradle\libs.versions.toml" >nul 2>&1 && set "USES_JRUN=1"
if not defined USES_JRUN exit /b 0
set "CONFIG_TMP=!BUILD_ROOT!\jrun.toml.tmp"
>"!CONFIG_TMP!" echo main = "Main"
>>"!CONFIG_TMP!" echo.
>>"!CONFIG_TMP!" echo [scripts]
>>"!CONFIG_TMP!" echo dev = "Main"
move /y "!CONFIG_TMP!" "!BUILD_ROOT!\jrun.toml" >nul
echo Created !BUILD_ROOT!\jrun.toml 1>&2
exit /b 0
```

The generated content is ASCII-only, so CMD code pages do not affect it.

- [ ] **Step 4: Rewrite CMD global delegation**

In `global_main`, treat a settings-only directory as a Gradle build dir:

```bat
if exist "!DIR!\build.gradle.kts" goto global_found
if exist "!DIR!\build.gradle" goto global_found
if exist "!DIR!\settings.gradle.kts" goto global_found
if exist "!DIR!\settings.gradle" goto global_found
```

Replace all project-local delegation with self re-entry:

```bat
:global_found
call :find_build_root "!DIR!"
set "JRUN_PROJECT_DIR=!DIR!"
set "JRUN_BUILD_ROOT=!BUILD_ROOT!"
call "%~f0" %*
exit /b !ERRORLEVEL!
```

Remove the branches that call `!DIR!\jrun.bat` or generate it.

- [ ] **Step 5: Rewrite CMD module dispatch**

Read the map from the build root:

```bat
set "MODULES_FILE=!BUILD_ROOT!\build\jrun\modules.properties"
if exist "!MODULES_FILE!" (
    for /f "usebackq tokens=1,* delims=" %%A in ("!MODULES_FILE!") do (
        if "%%A"=="!MODULE!" if not defined MODULE_DIR set "MODULE_DIR=%%B"
    )
)
```

Remove fallback construction from the module name. If missing, initialize all modules once from the build root:

```bat
if defined MODULE_DIR goto module_resolve
if defined MODULE_PREPARED goto module_missing
set "MODULE_PREPARED=1"
echo Preparing module mapping ^(Gradle jrunInit^)... 1>&2
pushd "!BUILD_ROOT!"
call "!GRADLEW!" --quiet --console=plain jrunInit
set "RC=!ERRORLEVEL!"
popd
if not "!RC!"=="0" exit /b !RC!
goto module_dispatch

:module_resolve
set "MODULE_DIR=!MODULE_DIR:/=\!"
set "MODULE_PROJECT_DIR=!BUILD_ROOT!\!MODULE_DIR!"
if not exist "!MODULE_PROJECT_DIR!" goto module_missing
set "JRUN_PROJECT_DIR=!MODULE_PROJECT_DIR!"
set "JRUN_BUILD_ROOT=!BUILD_ROOT!"
call "%~f0" !MODULE_ARGS!
exit /b !ERRORLEVEL!

:module_missing
echo jrun: module '!MODULE!' does not exist or does not apply the jrun plugin 1>&2
exit /b 1
```

Be careful with `%` versus `!` expansion inside blocks; keep the existing batch style and test on Windows CI.

- [ ] **Step 6: Update CMD `jrun init`**

Mirror bash:

- do not copy `%~f0` to `jrun.bat` in the new project;
- write `jrun.toml` containing the same four lines;
- remove the `jrun {}` block from generated `build.gradle.kts`;
- update help text from project `./jrun` references to system `jrun` references.

- [ ] **Step 7: Check encoding and compile the tests**

```bash
python3 - <<'PY'
from pathlib import Path
b = Path('src/main/resources/jrun/jrun.bat').read_bytes()
assert all(x < 128 for x in b), 'jrun.bat must stay ASCII'
print('bat ascii ok')
PY
bash gradlew compileTestJava --console=plain
```

Expected: ASCII check passes and Windows-only tests compile. They will be skipped locally.

- [ ] **Step 8: Commit**

```bash
git add src/main/resources/jrun/jrun.bat src/test/java/com/archforge/jrun/JrunBatFunctionalTest.java
git commit -m "feat!: run projects through the system cmd launcher"
```

---

## Task 7: Finish migrating tests away from project-local launchers

**Files:**
- Modify: `src/test/java/com/archforge/jrun/*.java` as indicated by compile/runtime failures
- Delete: `src/test/java/com/archforge/jrun/JrunScriptsDslFunctionalTest.java`

- [ ] **Step 1: Run the complete test class list and classify failures**

Run:

```bash
bash gradlew test --console=plain
```

Classify every failure into exactly one of:

1. fixture still writes `jrun {}` in a build script — migrate it to `jrun.toml` using the mapping in Task 2;
2. test assumes default `jrun` / `jrun.bat` generation — either add explicit `launchers` to the fixture when testing the escape hatch, or update the assertion to the system-entry behavior;
3. test invokes `projectDir.resolve("jrun")` directly for normal behavior — switch to the `jrun(...)` system-entry helper;
4. production bug introduced by the refactor — fix the production code, not the assertion.

- [ ] **Step 2: Update CLI/module-map expectations**

In `JrunCliFunctionalTest`, rename `multiModuleBuildsGetLaunchersAndAModuleMap` to reflect the new behavior. Assert no launchers exist by default and assert module metadata/map content. Add explicit launcher coverage only in `JrunPluginFunctionalTest`.

- [ ] **Step 3: Re-run tests until green**

Run:

```bash
bash gradlew test --console=plain
```

Expected: all enabled Linux tests pass; Windows-only bat tests are skipped locally. Do not commit with a failing test merely because it needs Windows — it must still compile and be logically correct.

- [ ] **Step 4: Commit**

```bash
git add src/test/java
git commit -m "test: migrate fixtures to system jrun and jrun.toml"
```

---

## Task 8: Update product documentation

**Files:**
- Create: `docs/usage.md`
- Create: `docs/usage.zh-CN.md`
- Modify: `README.md`
- Modify: `README.zh-CN.md`
- Modify: `docs/comparison.md`
- Modify: `docs/comparison.zh-CN.md`

- [ ] **Step 1: Write `docs/usage.md`**

Include these sections with concrete commands and TOML examples:

```text
1. Install the system command
2. Create a project with jrun init
3. First run in an existing project and automatic jrun.toml
4. Single-project commands: default target, source file, named scripts, add, build
5. Full jrun.toml reference
6. Standard Gradle multi-module: container root
7. Nested modules and custom projectDir
8. Running from the root with jrun -m
9. Running directly inside a module
10. Optional project-local launchers escape hatch
11. Migration from jrun {}
12. Versioning note: runtime behavior follows the system installation
```

Use examples consistent with the parser schema. Do not document `./jrun` as the normal interface.

- [ ] **Step 2: Write `docs/usage.zh-CN.md`**

Translate the same content; examples and commands must remain byte-for-byte identical except prose.

- [ ] **Step 3: Rewrite README entry points**

Update both READMEs so:

- quick start uses `jrun`, not `./jrun`;
- generated-files table no longer lists `jrun` / `jrun.bat` as default project-root outputs;
- configuration examples are TOML, not `jrun {}`;
- the generated file table includes root `jrun.toml` as a user-edited input and `build/jrun/*` as generated metadata;
- the multi-module section covers container roots, nested paths, custom dirs, root `-m`, and module-direct execution;
- the versioning section explicitly says the project-local launcher pinning model was removed.

- [ ] **Step 4: Update comparison docs**

Replace claims that jrun is "a plugin plus generated project launcher" with "a plugin plus system command reading root `jrun.toml`". Update the multi-module row.

- [ ] **Step 5: Check links and consistency**

Run:

```bash
python3 - <<'PY'
from pathlib import Path
for name in ['README.md', 'README.zh-CN.md', 'docs/usage.md', 'docs/usage.zh-CN.md']:
    text = Path(name).read_text()
    assert './jrun add' not in text, f'{name}: stale ./jrun command'
    assert '```kotlin\njrun {' not in text, f'{name}: stale Kotlin DSL example'
print('docs consistency ok')
PY
```

- [ ] **Step 6: Commit**

```bash
git add README.md README.zh-CN.md docs
git commit -m "docs: document system jrun and root TOML usage"
```

---

## Task 9: Migrate `jrun-test` examples

**Files:**
- Modify: `../jrun-test/*/build.gradle.kts`
- Create: `../jrun-test/*/jrun.toml` where the example had `jrun {}` configuration
- Modify: `../jrun-test/README.md`
- Modify multi-module files under `../jrun-test/12-multi-module/`

- [ ] **Step 1: Migrate single-project examples**

For each example, remove the `jrun {}` block and create an equivalent root `jrun.toml`. Exact mappings:

`00-java-basic/jrun.toml`:

```toml
main = "Hello"

[scripts]
hello = "Hello.java"
verify = "gradle:build"
```

Move its `tasks.register<JavaExec>("hello2") { jrunMain(...) }` block out of the deleted `jrun {}` block but keep it in `build.gradle.kts`.

`01-kotlin/jrun.toml`:

```toml
main = "com.example.MainKt"

[scripts]
hello = "com.example.MainKt"
greeter = "Main.kt"
verify = "gradle:build"
```

`02-groovy/jrun.toml`:

```toml
main = "com.example.Main"

[scripts]
hello = "com.example.Main"
script = "Main.groovy"
verify = "gradle:build"
```

`03-mixed-kotlin-java/jrun.toml`:

```toml
main = "com.example.MainKt"

[scripts]
hello = "Main.kt"
verify = "gradle:build"
```

`04-mixed-groovy-java/jrun.toml`:

```toml
main = "com.example.Main"

[scripts]
hello = "Main.groovy"
verify = "gradle:build"
```

`05-lombok` and `06-mapstruct/jrun.toml`:

```toml
main = "com.example.Main"

[scripts]
demo = "com.example.Main"
verify = "gradle:build"
```

`07-mirrors/jrun.toml`:

```toml
main = "com.example.App"

[scripts]
dev = "com.example.App"
dev-alt = "com.example.App --server.port=18071"
```

`08-quarkus/jrun.toml`:

```toml
[scripts]
dev = "gradle:quarkusDev"
build = "gradle:quarkusBuild"
verify = "gradle:test"
```

`09-micronaut/jrun.toml`:

```toml
main = "com.example.App"

[scripts]
dev = "com.example.App"
verify = "gradle:build"
```

`10-ktor/jrun.toml`:

```toml
main = "com.example.AppKt"

[scripts]
dev = "App.kt"
verify = "gradle:build"
```

`11-version-matrix/jrun.toml`:

```toml
main = "Hello"

[scripts]
hello = "Hello.java"
verify = "gradle:build"
```

- [ ] **Step 2: Migrate the multi-module example**

Create `12-multi-module/jrun.toml`:

```toml
[modules.app]
main = "com.example.app.App"

[modules.app.scripts]
dev = { target = "com.example.app.App", args = ["multi module"] }
```

Remove the `jrun {}` block from `12-multi-module/app/build.gradle.kts`. Keep the root plugin application because the example also tests root metadata behavior. Do not rely on checked-in project-local launchers for verification; use a system copy produced by `jrunDist`.

- [ ] **Step 3: Update `jrun-test/README.md`**

Document that examples now use system `jrun` plus `jrun.toml`; include one container-root/nested-module example pointing to `12-multi-module`.

- [ ] **Step 4: Verify representative examples**

From `jrun-gradle-plugin`, first build release assets:

```bash
bash gradlew jrunDist --console=plain
```

Use `build/dist/jrun` as the system launcher. Run:

```bash
cd ../jrun-test/00-java-basic
bash ../../jrun-gradle-plugin/build/dist/jrun hello
cd ../12-multi-module
bash ../../jrun-gradle-plugin/build/dist/jrun -m app dev
(cd app && bash ../../../jrun-gradle-plugin/build/dist/jrun dev)
```

Expected outputs: `hello` prints the basic example output; both multi-module commands print `Hello, multi module (from lib)`.

- [ ] **Step 5: Commit in the example repository**

```bash
cd ../jrun-test
git add .
git commit -m "test: migrate examples to system jrun and jrun.toml"
```

Do not push unless the user separately asks.

---

## Task 10: Full verification and compatibility assessment

**Files:**
- Modify only defects uncovered by verification.

- [ ] **Step 1: Run full plugin verification**

```bash
bash gradlew build --console=plain
git diff --check
```

Expected: build successful, all enabled tests pass, `validatePlugins` passes, no whitespace errors.

- [ ] **Step 2: Run shell/encoding checks**

```bash
bash -n src/main/resources/jrun/jrun.sh
python3 - <<'PY'
from pathlib import Path
b = Path('src/main/resources/jrun/jrun.bat').read_bytes()
assert all(x < 128 for x in b), 'jrun.bat must stay ASCII'
print('shell syntax and bat ascii ok')
PY
```

- [ ] **Step 3: Check Gradle compatibility**

Run the compatibility test only if the local JDK setup permits it:

```bash
bash gradlew test -PgradleCompatVersion=8.14.3 --console=plain
```

If Gradle 8.14 cannot run on the local JDK, rerun with JDK 21 as `JAVA_HOME` according to `AGENTS.md`; do not weaken the production code merely to accommodate an unsupported test environment.

- [ ] **Step 4: Review the final diff against the spec**

Check each spec section:

- default no launcher generation;
- old launchers untouched and ignored by system command;
- root TOML schema and validation;
- automatic minimal config creation;
- root-container, nested, custom-dir multi-module;
- root `-m` and module-direct execution;
- docs and examples;
- old DSL removed.

Fix any missing item before finalizing. Do not use a subagent for this self-review.

- [ ] **Step 5: Final commit if verification required fixes**

```bash
git add -A
git commit -m "fix: finish system jrun migration verification"
```

If no fixes were needed, do not create an empty commit.

---

## Known risks accepted by the design

- Windows CMD behavior cannot be executed on this Linux development host; `JrunBatFunctionalTest` must pass in Windows CI.
- Plugin/launcher versions are no longer pinned per project. This is intentional, but documentation must make it visible.
- Plugin detection before first run is heuristic. It checks module/root build scripts and the version catalog; exotic indirect plugin application may require creating `jrun.toml` manually once.
- Modules with no `build.gradle` at all are not direct execution contexts. They can still be run through root `jrun -m`; this limitation follows the approved spec's nearest-build-file rule.
