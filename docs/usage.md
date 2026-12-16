# Using jrun

[中文](usage.zh-CN.md) · [README](../README.md)

jrun is a system command plus a Gradle plugin. The plugin prepares a small runtime cache under `build/jrun/`; the system command reuses that cache and starts Gradle only when an input changed. Projects are configured by one `jrun.toml` at the Gradle build root.

## 1. Install the system command

```bash
# Linux / macOS (x86_64 and arm64)
curl -fsSL https://github.com/sofn/jrun-gradle-plugin/releases/latest/download/install.sh | sh
```

```powershell
# Windows (PowerShell)
powershell -ExecutionPolicy ByPass -c "irm https://github.com/sofn/jrun-gradle-plugin/releases/latest/download/install.ps1 | iex"
```

Check the installation:

```bash
jrun --version
```

The installed command is the normal interface. A project does not need a generated `jrun` or `jrun.bat` file in its root directory.

## 2. Create a project with `jrun init`

```bash
jrun init demo
cd demo
jrun
```

The new project contains:

```text
demo/
├── settings.gradle.kts
├── build.gradle.kts
├── jrun.toml
├── gradlew / gradlew.bat      (when the wrapper template is installed)
├── gradle/wrapper/
├── main/Main.java
└── .gitignore
```

It intentionally does not contain project-root `jrun` or `jrun.bat` launchers.

Until the plugin is available from the Gradle Plugin Portal, use a composite build for local development:

```kotlin
// settings.gradle.kts
pluginManagement {
    includeBuild("../jrun-gradle-plugin")
}
```

`JRUN_PLUGIN_DIR=../jrun-gradle-plugin jrun init demo` writes that block automatically.

## 3. First run in an existing project

Apply the plugin in `build.gradle` or `build.gradle.kts`:

```kotlin
plugins {
    id("com.archforge.jrun") version "0.2.0"
}
```

Then run any target through the system command:

```bash
jrun dev
```

If the build root has no `jrun.toml`, the first run creates this minimal file and then continues:

```toml
main = "Main"

[scripts]
dev = "Main"
```

Commit `jrun.toml` and edit it like any other build input. Changing it invalidates the runtime cache. Module-local `jrun.toml` files are ignored; multi-module configuration belongs in the build-root file.

## 4. Single-project commands

| Command | Meaning |
| --- | --- |
| `jrun` | run the `main` target from `jrun.toml` |
| `jrun Hello.java [args]` | run a Java file in JDK single-file source mode |
| `jrun com.example.App [args]` | run a main class from the runtime classpath |
| `jrun <script> [args]` | run a named script and append extra arguments |
| `jrun add [--test \| --config <name>] <group:artifact[:version]>...` | edit the Gradle `dependencies` block, resolve the result, and roll it back if resolution fails |
| `jrun build \| test \| clean \| classes \| jar \| check` | run the corresponding Gradle task |
| `jrun --rebuild <target>` | refresh the runtime cache before running |
| `jrun prepare` | refresh the runtime cache without running an application target |
| `jrun --version` | print the system launcher version |

Source files are resolved from the calling directory, the project directory, or `main/`. Java files run without writing `.class` files next to the source. Kotlin, Groovy, and Scala files are compiled through Gradle first.

`jrun add` edits only `build.gradle` or `build.gradle.kts`; dependencies do not belong in `jrun.toml`.

## 5. `jrun.toml` reference

The file is UTF-8 TOML. Unknown keys and wrong value types are configuration errors.

```toml
main = "com.example.demo.App"
task-prefix = "jrun"
generate-intellij-runs = true

# Optional compatibility escape hatch; normally omit this.
# launchers = ["bash", "cmd"]

[scripts]
dev = "com.example.demo.App"
verify = "gradle:build"
codegen = "shell:./tools/gen.sh"
hello = "Hello.java --whitespace-split"

[scripts.api]
target = "com.example.demo.App"
args = ["--server.port=8080", "--greeting=hello world"]
depends-on = ["codegen"]
```

Top-level fields:

| Field | Default | Meaning |
| --- | --- | --- |
| `main` | empty | target used when `jrun` has no target argument |
| `scripts` | empty | named scripts |
| `task-prefix` | `"jrun"` | prefix for generated Gradle script tasks |
| `generate-intellij-runs` | `true` | generate `.run/jrun - <name>.run.xml` files |
| `launchers` | absent | optional project-local launcher escape hatch |
| `modules` | empty | per-project configuration in a multi-module build |

Script targets have four forms:

| Target form | Meaning |
| --- | --- |
| `Xxx.java` / `Xxx.kt` / `Xxx.groovy` / `Xxx.scala` | source file |
| `a.b.C` or `C` | main class on the runtime classpath |
| `gradle:task [args]` | Gradle task |
| `shell:command` | shell command run in the project directory |

A string script keeps the simple legacy behavior: fixed arguments are split on whitespace. Use table form when an argument contains spaces or when the script needs dependencies:

```toml
[scripts.hello]
target = "Hello.java"
args = ["hello world", "say \"hi\""]
depends-on = ["codegen"]
```

- `target` is required in table form.
- Every element of `args` is passed as exactly one argument.
- `depends-on` names other scripts; they run first in order and the first failure stops the chain.
- `args` is valid only for Java targets. Put arguments for `shell:` and `gradle:` targets in the command itself.

## 6. Standard Gradle multi-module builds

A normal Gradle build can use a settings-only container root:

```kotlin
// settings.gradle.kts
rootProject.name = "demo"
include("app", "lib")
```

Apply jrun only to the modules that should be runnable:

```kotlin
// app/build.gradle.kts
plugins {
    id("com.archforge.jrun") version "0.2.0"
}
```

The container root does not need a `build.gradle(.kts)` and does not need to apply the plugin. Configuration for every runnable module still lives in the root `jrun.toml`:

```toml
[modules.app]
main = "com.example.app.App"

[modules.app.scripts]
dev = "com.example.app.App"
```

Module keys are Gradle project paths without the leading colon. The physical module directory does not matter.

## 7. Nested modules and custom project directories

For nested Gradle project paths, quote the TOML key:

```kotlin
// settings.gradle.kts
include("services:api")
project(":services:api").projectDir = file("custom/api")
```

```toml
[modules."services:api"]
main = "com.example.api.ApiApp"

[modules."services:api".scripts]
dev = "com.example.api.ApiApp"
```

The key is `services:api` because that is the Gradle project path. It is not `custom/api` and does not depend on the directory name.

## 8. Running from the root with `jrun -m`

From the build root:

```bash
jrun -m app dev
jrun -m services:api dev
jrun -m :services:api dev   # leading colon is accepted too
```

The launcher reads `build/jrun/modules.properties`. If the map is missing, it runs unqualified `jrunInit` once at the build root, which executes the task in every module that applies the plugin, and then reads the map again.

The map is authoritative. jrun does not guess `services:api -> services/api`, so custom project directories work and unknown module names fail with a clear "does not exist or does not apply the jrun plugin" error.

A settings-only root is a dispatch context, not an execution project. Running an ordinary target there fails with a message telling you to use `-m` or enter a module directory.

## 9. Running directly inside a module

Enter any directory below the module and run the system command normally:

```bash
cd custom/api
jrun dev
```

jrun finds the nearest `build.gradle(.kts)` as the execution project, then finds the nearest `settings.gradle(.kts)` as the build root. The module reads its section of the root `jrun.toml`; it does not read `custom/api/jrun.toml`.

## 10. Optional project-local launchers

If a machine cannot install the system command, explicitly opt into compatibility launchers:

```toml
launchers = ["bash", "cmd"]
```

`jrunInit` then writes `jrun` and/or `jrun.bat` in that project directory. These files are only a compatibility escape hatch. New projects should use the system command instead.

Changing or removing `launchers` does not delete old launcher files. Remove leftover files manually if you do not want them. The system command always uses the installed implementation and ignores project-local copies.

## 11. Migration from `jrun {}`

The Gradle `jrun {}` DSL has been removed. Move runtime configuration into the build-root `jrun.toml`:

```toml
main = "com.example.demo.App"

[scripts]
dev = "com.example.demo.App"
verify = "gradle:build"
codegen = "shell:./tools/gen.sh"

[scripts.api]
target = "com.example.demo.App"
args = ["--server.port=8080", "--greeting=hello world"]
depends-on = ["codegen"]
```

Migration rules:

| Old Gradle DSL | New TOML |
| --- | --- |
| `mainClass = "com.example.App"` | `main = "com.example.App"` |
| `script("dev", "com.example.App")` | `dev = "com.example.App"` under `[scripts]` |
| `args("--x=1", "hello world")` | `args = ["--x=1", "hello world"]` in a `[scripts.<name>]` table |
| `dependsOn("codegen")` | `depends-on = ["codegen"]` |
| `taskPrefix = "run"` | `task-prefix = "run"` |
| `generateIntellijRuns = false` | `generate-intellij-runs = false` |
| `launchers = ["bash"]` | `launchers = ["bash"]` |
| module configuration in module build scripts | `[modules.<gradle-path>]` in the root file |

`jrunMain("com.example.App")` remains available for hand-written `JavaExec` tasks because it is not part of the script DSL.

## 12. Versioning model

Runtime behavior follows the system-installed `jrun` / `jrun.bat`. Projects no longer pin a launcher implementation the way `gradlew` pins a Gradle distribution.

`jrun init` writes the plugin version matching the system launcher version. If you manually upgrade either the plugin or the installed command, keep their versions compatible. The files under `build/jrun/` are an internal protocol between those two components.

## Shebang scripts and JVM options

With the system command on `PATH`, a Java file can be directly executable:

```java
#!/usr/bin/env -S jrun
public class Hello {
    public static void main(String[] args) {
        System.out.println("hi " + String.join(" ", args));
    }
}
```

Keep shebang files outside `main/`: `javac` rejects `#!` in normal compilation units. The launcher gives the JDK an extensionless copy for which the source launcher skips the first line.

JVM options come from `JAVA_OPTS`, then `JRUN_OPTS` (the later one wins):

```bash
JRUN_OPTS="-Xmx512m -Dspring.profiles.active=dev" jrun dev
```
