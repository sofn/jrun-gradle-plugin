# System-only jrun with root `jrun.toml` — design

Date: 2026-12-16
Status: approved by user

## Goal

Make the system-installed `jrun` / `jrun.bat` the normal way to run a project. A project no longer needs generated `jrun` or `jrun.bat` files in its root directory. Project-specific runtime configuration moves from the Gradle `jrun {}` DSL into a single TOML file at the Gradle build root.

The design must work with standard Gradle multi-module builds, including container root projects, nested project paths, and custom module directories.

## Approved product decisions

1. Default behavior changes: applying the plugin does not generate project-root `jrun` / `jrun.bat` files.
2. Existing project-root launchers are not deleted merely because the default changed. They are leftover user-visible files; the global command ignores them.
3. The global command always uses the system-installed launcher implementation. It does not delegate to a project-local launcher.
4. A root-level `jrun.toml` completely replaces the Gradle `jrun {}` DSL. The old DSL is removed without an automatic migration layer.
5. `jrun.toml` uses TOML-style lowercase / hyphenated field names.
6. Multi-module configuration lives only in the build-root `jrun.toml`; per-module `jrun.toml` files are not part of the configuration model.
7. If a jrun project has no root `jrun.toml`, the first run through the system command creates a minimal one automatically.
8. TOML is parsed once, on the Java/Gradle-plugin side. bash and CMD launchers do not parse TOML.
9. Usage documentation must be added under `docs/` in English and Chinese.
10. This is a breaking change. Users migrate existing `jrun {}` configuration manually.

## User-facing behavior

### Single project

- Normal entry point: `jrun [target] [args...]`; not `./jrun`.
- `jrun init [dir]` creates a Gradle wrapper, minimal sources, build files, and `jrun.toml`. It does not copy `jrun` or `jrun.bat` into the new project.
- On the first run in a project using the plugin, if the build root has no `jrun.toml`, the launcher writes this minimal file before continuing:

```toml
main = "Main"

[scripts]
dev = "Main"
```

- The file is intended to be committed and edited by the user.
- `jrun add` continues to edit only the Gradle `dependencies` block; it does not write dependency information to `jrun.toml`.

### Project-local launchers

- By default the plugin neither creates nor deletes `jrun` / `jrun.bat` in project directories.
- An explicit compatibility escape hatch remains in `jrun.toml`:

```toml
launchers = ["bash", "cmd"]
```

- When `launchers` is explicitly present and non-empty, the plugin generates the requested project-local launchers. It never deletes unrequested or leftover files; users remove those files manually if desired. These files are for direct use in environments without a system installation. The global system command still ignores them.
- Because explicit launcher generation is only a compatibility escape hatch, new documentation should present the system command as the normal interface.

## `jrun.toml` schema

The file is UTF-8 TOML. Unknown keys are errors. Wrong value types are errors. Error messages must identify `jrun.toml` and, when available from the parser, the line/column.

### Root project example

```toml
main = "Main"
task-prefix = "jrun"
generate-intellij-runs = true

[scripts]
dev = "Main"
verify = "gradle:build"
codegen = "shell:./tools/gen.sh"

[scripts.hello]
target = "Hello.java"
args = ["hello world"]
depends-on = ["codegen"]
```

### Multi-module example

```toml
# Optional root-project configuration. A container root can omit this.
main = "com.example.root.App"

[scripts]
verify = "gradle:build"

# Keys below [modules] are Gradle project paths without the leading colon.
[modules.app]
main = "com.example.app.App"

[modules.app.scripts]
dev = { target = "com.example.app.App", args = ["multi module"] }

# Nested project paths need quoted TOML keys.
[modules."services:api"]
main = "com.example.api.ApiApp"

[modules."services:api".scripts]
dev = "com.example.api.ApiApp"
```

### Field meanings

Top-level and module-level fields:

- `main` — optional default target used when no target argument is given.
- `scripts` — table of named scripts.
- `task-prefix` — optional Gradle task prefix; default `jrun`.
- `generate-intellij-runs` — optional boolean; default `true`.
- `launchers` — optional array containing `bash` and/or `cmd`; absent or empty means do not touch project-local launchers.

`modules` is valid only at the top level.

Script forms:

- String form keeps the current simple semantics, including whitespace-split fixed arguments and the existing `gradle:` / `shell:` prefixes.
- Table form has:
  - required `target` string;
  - optional `args` array of strings, preserved exactly without shell splitting;
  - optional `depends-on` array of script names.

Script names, dependency cycles, reserved task names, and target syntax are validated by the existing `ScriptResolver` rules.

## Gradle project and module model

### Build root and execution project

The launcher distinguishes two directories:

- `JRUN_BUILD_ROOT`: nearest ancestor containing `settings.gradle` or `settings.gradle.kts`. If none exists, the execution project directory is used.
- `JRUN_PROJECT_DIR`: nearest ancestor containing `build.gradle` or `build.gradle.kts`, except that the build root itself may be used as a dispatch-only context for `jrun -m` when it has only a settings file.

This supports standard Gradle builds where the root project is only a container.

### Root container projects

A root project may have no build file or may not apply the jrun plugin. In that case:

- `jrun -m <module> <command>` works from the root;
- direct target execution in the root fails with a clear message saying the root project does not use jrun and suggesting `-m` or running inside a module;
- modules that apply the plugin still read the root `jrun.toml` normally.

### Module selection

- Direct execution uses the nearest build-file project, so `cd services/app && jrun dev` executes that module.
- `-m` accepts the same keys currently written to `modules.properties`: full Gradle project path (`services:app` or `:services:app`) and simple project name (`app`) when present in the map.
- The physical module directory is resolved through `modules.properties`; it does not have to match the Gradle project name.
- The TOML module key is the Gradle project path without the leading colon. Nested keys containing `:` must be quoted in TOML.

### Module map generation

`build/jrun/modules.properties` must be written even when the root project does not apply the plugin.

Implementation direction:

- every project applying the plugin registers a `projectsEvaluated` hook;
- after evaluation, each hook writes the same complete map from the root project object;
- duplicate writes are harmless because the content is deterministic and `writeIfChanged` avoids touching unchanged content.

The map contains only subprojects that apply `com.archforge.jrun`, sorted by Gradle path.

### `-m` dispatch and self-healing

The launcher no longer requires or invokes `<module>/jrun` or `<module>/jrun.bat`.

Dispatch flow:

1. Read the build-root `build/jrun/modules.properties`.
2. If the module is found, re-enter the same system launcher with `JRUN_PROJECT_DIR` set to the resolved module directory and `JRUN_BUILD_ROOT` left at the build root.
3. If the module is not found or the map is missing, run unqualified `jrunInit` once from the build root so Gradle executes that task in every project that has it.
4. Re-read the map and retry.
5. If still unresolved, report that the module does not exist or does not apply the jrun plugin.

The old conventional fallback `a:b -> a/b` is removed. The generated map is authoritative, which avoids confusing custom directories, typoed module names, and directories that do not apply the plugin.

## Launcher architecture

### Mode selection

The bash and CMD launchers are still single files used for both global and project execution, but the project directory is decoupled from the launcher file location.

- If internal `JRUN_PROJECT_DIR` is present, the launcher enters project mode for that directory.
- Otherwise, if the launcher file itself is inside a project (for example, an explicitly generated compatibility launcher), it enters project mode for that directory.
- Otherwise it behaves as the global command.

The global command locates the project and re-enters the same executable with internal environment variables:

- bash: re-execute the same script with `JRUN_PROJECT_DIR` and `JRUN_BUILD_ROOT` in the environment;
- CMD: `call` the same batch file with those variables set in the local environment.

These variables are implementation details, not user-facing configuration.

### Auto-creating `jrun.toml`

Before entering project mode, the global launcher:

1. determines the build root;
2. checks `<build-root>/jrun.toml`;
3. if missing and the project uses `com.archforge.jrun`, writes the minimal TOML file atomically or as safely as the platform allows;
4. continues into project mode.

If no plugin usage can be detected, the command keeps walking upward or reports that the current directory is not in a jrun project. Plugin detection is heuristic and covers direct module application as well as root `subprojects` / `allprojects` application by checking root and module build scripts and `gradle/libs.versions.toml` for `com.archforge.jrun`.

### Runtime execution

Project mode keeps the existing fast path:

- `build/jrun/<platform>/source.args` and `class.args`;
- `build/jrun/default-target.txt`;
- `build/jrun/scripts/*`;
- content fingerprints in `inputs.sha256` and `sources.sha256`.

`jrun.toml` becomes a build input for the root and every module. Creating or editing it invalidates the cache through the same input-candidate and content-hash mechanism as other build files.

## Gradle plugin architecture

### Configuration parsing

Add two small configuration components:

- `JrunConfig` — immutable root/project configuration model;
- `JrunTomlParser` — parses and validates TOML into that model.

Use an explicit Java TOML dependency such as `org.tomlj:tomlj`; do not rely on Gradle's internal classpath copy.

For a project:

- root project uses the top-level configuration;
- subproject uses `[modules.<path-without-leading-colon>]`, or an empty module configuration if absent;
- `main`, scripts, task prefix, IntelliJ generation, and launcher settings come only from this model.

### Removed Gradle DSL

Remove:

- `JrunExtension`;
- `JrunScript`;
- the Kotlin top-level `script(...)` DSL in `JrunScriptDsl.kt`;
- all documentation and error text that tells users to configure scripts through `jrun {}`.

Keep `jrunMain(...)` for handwritten `JavaExec` tasks, but update its error messages to point to `jrun.toml`.

### Warnings and validation

- A `jrun.toml` inside a non-root project directory is not read. The plugin warns that only the build-root file is used.
- Missing root `jrun.toml` is treated as an empty configuration during plain Gradle builds. The system launcher is responsible for auto-creating it on first interactive use.
- Invalid TOML or schema errors fail configuration with precise messages.
- Dynamic Gradle configuration is not migrated automatically.

## Versioning semantics

This design intentionally drops gradlew-style per-project launcher pinning. Runtime behavior follows the system-installed jrun version.

`jrun init` writes the plugin version matching the system launcher version. Users who manually change plugin or CLI versions are responsible for keeping them compatible. The runtime metadata format therefore becomes compatibility-sensitive: future changes must either remain backward-compatible or introduce explicit versioned handling.

## Error handling

- Invalid or missing Java/Gradle environment: existing launcher errors remain unchanged.
- Missing root config during normal system use: auto-created as described above.
- Invalid config: Gradle configuration fails with file location and schema explanation.
- Root container direct run: clear error explaining that the root does not apply jrun and suggesting `jrun -m` or running in a module.
- Unknown module in `-m`: after one refresh attempt, report that the module is absent or does not apply the plugin.
- Gradle initialization failure: preserve Gradle output and exit nonzero.
- Launcher-write failures: do not delete or corrupt existing user files; report the filesystem error.

## Documentation

Add usage documentation under `docs/` in English and Chinese. It must cover at least:

- system installation and `jrun init`;
- single-project first run and automatic `jrun.toml` creation;
- full `jrun.toml` examples;
- root-container multi-module projects;
- nested modules and custom module directories;
- running from the root with `jrun -m`;
- running directly inside a module;
- the explicit project-local launcher escape hatch;
- migration from `jrun {}` to `jrun.toml`.

Update `README.md`, `README.zh-CN.md`, comparison docs, and generated examples so the normal interface is `jrun`, not `./jrun`.

## Testing plan

### Unit tests

- TOML parsing of valid root and module configuration.
- Table-form scripts with exact array arguments and `depends-on`.
- Unknown keys and wrong types.
- Nested module path keys such as `services:app`.
- ScriptResolver validation still applies to config-file scripts.

### TestKit tests

- Default plugin application does not create project-root launchers.
- Existing project-root launchers are untouched when `launchers` is absent.
- Explicit `launchers` generates requested launchers.
- Root-only TOML drives root and module runtime metadata.
- Editing `jrun.toml` invalidates runtime caches.
- Container-root builds produce `modules.properties` when only subprojects apply the plugin.
- Nested and custom module directories resolve correctly.

### bash end-to-end tests

- Global `jrun` runs a project with no project-local launcher.
- First run auto-creates the minimal `jrun.toml`.
- Direct module execution works in a container-root build.
- `-m` works from a container root with nested/custom module directories.
- Existing shebang, script dependency, source-mode, cache, and `add` behavior still works.

### CMD tests

Mirror the critical bash paths in `JrunBatFunctionalTest`; these run on Windows CI.

### Example repositories

Update `jrun-test` examples to use root `jrun.toml` and system-command documentation. Do not rely on project-local launchers for the normal path.

## Non-goals

- No automatic migration of arbitrary dynamic Gradle `jrun {}` configuration.
- No TOML parsing in bash or CMD.
- No per-module `jrun.toml` configuration model.
- No PowerShell launcher.
- No composite-build / included-build module model beyond ordinary Gradle subprojects.
- No deletion of existing project-local launchers by default.
