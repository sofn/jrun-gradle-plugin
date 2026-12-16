# 使用 jrun

[English](usage.md) · [README](../README.zh-CN.md)

jrun 由系统命令和 Gradle 插件组成。插件在 `build/jrun/` 下准备一个很小的运行缓存；系统命令复用这份缓存，只有输入变化时才启动 Gradle。项目统一由 Gradle 构建根目录下的一份 `jrun.toml` 配置。

## 1. 安装系统命令

```bash
# Linux / macOS (x86_64 and arm64)
curl -fsSL https://github.com/sofn/jrun-gradle-plugin/releases/latest/download/install.sh | sh
```

```powershell
# Windows (PowerShell)
powershell -ExecutionPolicy ByPass -c "irm https://github.com/sofn/jrun-gradle-plugin/releases/latest/download/install.ps1 | iex"
```

检查安装：

```bash
jrun --version
```

安装后的命令就是正常入口。项目根目录不需要生成 `jrun` 或 `jrun.bat` 文件。

## 2. 用 `jrun init` 创建项目

```bash
jrun init demo
cd demo
jrun
```

新项目包含：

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

它刻意不包含项目根目录的 `jrun` 或 `jrun.bat` 启动器。

在插件发布到 Gradle Plugin Portal 之前，本地开发可以使用 composite build：

```kotlin
// settings.gradle.kts
pluginManagement {
    includeBuild("../jrun-gradle-plugin")
}
```

`JRUN_PLUGIN_DIR=../jrun-gradle-plugin jrun init demo` 会自动写入这段配置。

## 3. 在已有项目里第一次运行

在 `build.gradle` 或 `build.gradle.kts` 中应用插件：

```kotlin
plugins {
    id("com.archforge.jrun") version "0.2.0"
}
```

然后通过系统命令运行任意目标：

```bash
jrun dev
```

如果构建根目录没有 `jrun.toml`，第一次运行会先创建这份最小配置，然后继续执行：

```toml
main = "Main"

[scripts]
dev = "Main"
```

把 `jrun.toml` 提交到仓库，并像其他构建输入一样编辑它。修改它会使用运行缓存失效。模块目录里的 `jrun.toml` 会被忽略；多模块配置统一写在构建根目录的文件里。

## 4. 单项目命令

| 命令 | 含义 |
| --- | --- |
| `jrun` | 运行 `jrun.toml` 里的 `main` 目标 |
| `jrun Hello.java [args]` | 用 JDK 单文件源码模式运行 Java 文件 |
| `jrun com.example.App [args]` | 运行运行时 classpath 上的 main class |
| `jrun <script> [args]` | 运行命名 script，并追加额外参数 |
| `jrun add [--test \| --config <name>] <group:artifact[:version]>...` | 修改 Gradle `dependencies` 块、解析结果，失败时自动回滚 |
| `jrun build \| test \| clean \| classes \| jar \| check` | 运行对应的 Gradle task |
| `jrun --rebuild <target>` | 先刷新运行缓存再执行 |
| `jrun prepare` | 只刷新运行缓存，不运行应用目标 |
| `jrun --version` | 打印系统启动器版本 |

源码文件会按调用目录、项目目录、`main/` 的顺序解析。Java 文件不会在源码旁写 `.class` 文件。Kotlin、Groovy、Scala 文件会先通过 Gradle 编译。

`jrun add` 只编辑 `build.gradle` 或 `build.gradle.kts`；依赖不写进 `jrun.toml`。

## 5. `jrun.toml` 参考

文件使用 UTF-8 TOML。未知字段和错误类型都会在配置阶段报错。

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

顶层字段：

| 字段 | 默认值 | 含义 |
| --- | --- | --- |
| `main` | 空 | 不带目标参数执行 `jrun` 时使用的目标 |
| `scripts` | 空 | 命名 scripts |
| `task-prefix` | `"jrun"` | 生成的 Gradle script task 前缀 |
| `generate-intellij-runs` | `true` | 生成 `.run/jrun - <name>.run.xml` |
| `launchers` | 缺省 | 可选的项目内启动器逃生门 |
| `modules` | 空 | 多模块构建中的按项目配置 |

script 目标有四种形式：

| 目标形式 | 含义 |
| --- | --- |
| `Xxx.java` / `Xxx.kt` / `Xxx.groovy` / `Xxx.scala` | 源码文件 |
| `a.b.C` 或 `C` | 运行时 classpath 上的 main class |
| `gradle:task [args]` | Gradle task |
| `shell:command` | 在项目目录中执行的 shell 命令 |

字符串 script 保留简单的旧语义：固定参数按空白拆分。参数包含空格，或 script 需要前置依赖时，使用表形式：

```toml
[scripts.hello]
target = "Hello.java"
args = ["hello world", "say \"hi\""]
depends-on = ["codegen"]
```

- 表形式必须写 `target`。
- `args` 的每个元素都原样作为一个参数传递。
- `depends-on` 写其他 script 的名字；它们先按顺序执行，第一个失败会停止整条链。
- `args` 只对 Java 目标有效。`shell:` 和 `gradle:` 的参数直接写进命令本身。

## 6. 标准 Gradle 多模块构建

普通 Gradle 构建可以使用只有 settings 的容器根项目：

```kotlin
// settings.gradle.kts
rootProject.name = "demo"
include("app", "lib")
```

只在需要运行的模块里应用 jrun：

```kotlin
// app/build.gradle.kts
plugins {
    id("com.archforge.jrun") version "0.2.0"
}
```

容器根目录不需要 `build.gradle(.kts)`，也不需要应用插件。所有可运行模块的配置仍然写在根 `jrun.toml`：

```toml
[modules.app]
main = "com.example.app.App"

[modules.app.scripts]
dev = "com.example.app.App"
```

模块 key 是去掉前导冒号的 Gradle 项目路径，与模块物理目录无关。

## 7. 嵌套模块和自定义项目目录

嵌套 Gradle 项目路径需要在 TOML 中给 key 加引号：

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

key 是 `services:api`，因为它是 Gradle 项目路径；不是 `custom/api`，也不依赖目录名。

## 8. 在根目录用 `jrun -m` 运行

在构建根目录：

```bash
jrun -m app dev
jrun -m services:api dev
jrun -m :services:api dev   # leading colon is accepted too
```

启动器读取 `build/jrun/modules.properties`。如果映射缺失，它会先在构建根目录执行一次不带项目路径的 `jrunInit`，让 Gradle 在每个应用插件的模块里执行这个 task，然后重新读取映射。

映射是唯一权威来源。jrun 不会猜测 `services:api -> services/api`，因此自定义项目目录可以正常工作，未知模块也会得到清晰的“不存在或未应用 jrun 插件”错误。

只有 settings 的根目录只是分发上下文，不是执行项目。在那里直接运行普通目标会失败，并提示使用 `-m` 或进入模块目录。

## 9. 直接进入模块运行

进入模块内任意目录，像平常一样运行系统命令：

```bash
cd custom/api
jrun dev
```

jrun 把最近的 `build.gradle(.kts)` 所在目录作为执行项目，再把最近的 `settings.gradle(.kts)` 所在目录作为构建根。模块读取根 `jrun.toml` 中自己的配置节；不会读取 `custom/api/jrun.toml`。

## 10. 可选的项目内启动器

如果某台机器不能安装系统命令，可以显式启用兼容启动器：

```toml
launchers = ["bash", "cmd"]
```

`jrunInit` 随后会在该项目目录写入 `jrun` 和/或 `jrun.bat`。这些文件只是兼容逃生门。新项目应当使用系统命令。

修改或删除 `launchers` 不会删除旧启动器文件。不想要残留文件时请手动删除。系统命令始终使用已安装的实现，并忽略项目内副本。

## 11. 从 `jrun {}` 迁移

Gradle `jrun {}` DSL 已经移除。把运行配置迁移到构建根目录的 `jrun.toml`：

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

迁移规则：

| 旧 Gradle DSL | 新 TOML |
| --- | --- |
| `mainClass = "com.example.App"` | `main = "com.example.App"` |
| `script("dev", "com.example.App")` | `[scripts]` 下的 `dev = "com.example.App"` |
| `args("--x=1", "hello world")` | `[scripts.<name>]` 表中的 `args = ["--x=1", "hello world"]` |
| `dependsOn("codegen")` | `depends-on = ["codegen"]` |
| `taskPrefix = "run"` | `task-prefix = "run"` |
| `generateIntellijRuns = false` | `generate-intellij-runs = false` |
| `launchers = ["bash"]` | `launchers = ["bash"]` |
| 模块构建脚本里的模块配置 | 根文件里的 `[modules.<gradle-path>]` |

`jrunMain("com.example.App")` 仍然可用于手写的 `JavaExec` task，因为它不属于 script DSL。

## 12. 版本模型

运行行为跟随系统安装的 `jrun` / `jrun.bat`。项目不再像 `gradlew` 固定 Gradle 发行版那样固定一份启动器实现。

`jrun init` 会写入与系统启动器版本相同的插件版本。如果手动升级插件或系统命令，请保持两者版本兼容。`build/jrun/` 下的文件是这两个组件之间的内部协议。

## Shebang 脚本和 JVM 参数

系统命令在 `PATH` 上时，Java 文件可以直接执行：

```java
#!/usr/bin/env -S jrun
public class Hello {
    public static void main(String[] args) {
        System.out.println("hi " + String.join(" ", args));
    }
}
```

shebang 文件要放在 `main/` 之外：`javac` 不接受普通编译单元里的 `#!`。启动器会把一个无扩展名副本交给 JDK，源码启动器会跳过副本的第一行。

JVM 参数先读 `JAVA_OPTS`，再读 `JRUN_OPTS`（后者优先）：

```bash
JRUN_OPTS="-Xmx512m -Dspring.profiles.active=dev" jrun dev
```
