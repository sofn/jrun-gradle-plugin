# jrun

**像 uv / cargo / npm 一样运行 Java**——扁平的 `main/` + `test/` 源码目录、快速的系统 `jrun` 命令，
以及根目录一份 `jrun.toml` 里的 npm 风格 scripts，底层仍然是普通 Gradle。

```kotlin
plugins { id("com.archforge.jrun") version "0.2.0" }
```

[English](README.md) · [使用文档](docs/usage.zh-CN.md) · [jrun、Jbang 与 gradlew run 对比](docs/comparison.zh-CN.md)

## 安装并运行

```bash
# Linux / macOS (x86_64 and arm64)
curl -fsSL https://github.com/sofn/jrun-gradle-plugin/releases/latest/download/install.sh | sh
```

```powershell
# Windows (PowerShell)
powershell -ExecutionPolicy ByPass -c "irm https://github.com/sofn/jrun-gradle-plugin/releases/latest/download/install.ps1 | iex"
```

```bash
jrun init my-app && cd my-app && jrun       # Hello from jrun
jrun add com.google.code.gson:gson:2.11.0   # edits build.gradle.kts, resolves, rolls back on failure
```

> 插件还没有发布到 Gradle Plugin Portal。在此之前，`jrun init` 和上面的片段需要
> [Portal 发布前使用](#portal-发布前使用) 中说明的 composite build。

## 为什么

- 源码放在 `main/` 和 `test/`——不再需要 `src/main/java`。
- 安装后的 `jrun` / `jrun.bat` 可以在项目根目录或任意模块目录使用；默认不会在项目根目录生成启动器。
- `package.json` 风格 scripts 写在 `jrun.toml`，支持数组参数、`shell:` 命令和 `depends-on`。
- 单文件可以像 Jbang 一样直接运行（`jrun Hello.java`），但**依赖仍然写在 `dependencies { }`**，
  不写进源码。
- 没有任何变化时，`jrun` 完全不启动 Gradle：直接执行 `java @argfile`。
- 每个 script 都会生成 Gradle task 和 IntelliJ 运行配置。

## 快速开始

`build.gradle.kts`

```kotlin
plugins {
    id("com.archforge.jrun") version "0.2.0"
    id("org.springframework.boot") version "4.1.2"   // only if you need it
}

// No repositories { } needed: when the project declares none, the plugin adds mavenCentral()
// (it never touches repositories you configured yourself).

dependencies {
    implementation(platform("org.springframework.boot:spring-boot-dependencies:4.1.2"))
    implementation("org.springframework.boot:spring-boot-starter-web")
}
```

`jrun.toml`

```toml
main = "com.example.demo.HelloApplication"

[scripts]
dev = "com.example.demo.HelloApplication"
codegen = "shell:./tools/gen.sh"
verify = "gradle:build"

[scripts.api]
target = "com.example.demo.HelloApplication"
args = ["--server.port=8080", "--greeting=hello world"]
depends-on = ["codegen"]
```

插件会自动配置 `sourceSets`、UTF-8 编译、JUnit Platform 和测试日志。

## 项目目录

```text
your-project/
├── settings.gradle.kts
├── build.gradle.kts
├── jrun.toml            ← user-edited runtime configuration
├── main/                ← main sources
│   ├── Hello.java              (default package at the root)
│   └── com/example/demo/       (packages as directories)
├── test/                ← test sources
├── resources/           ← main resources (optional)
└── build/jrun/          ← generated runtime cache
```

`main/` 和 `test/` 是源码根目录，因此**包名必须匹配目录**：
`main/com/example/demo/App.java` ⇔ `package com.example.demo;`。

## Scripts

目标有四种形式：

| 目标 | 含义 |
| --- | --- |
| `Xxx.java` / `Xxx.kt` / `Xxx.groovy` / `Xxx.scala` | 源码文件（Java 用单文件源码模式，其他语言先编译） |
| `a.b.C` 或 `C` | 运行时 classpath 上的 main class（默认包也可以） |
| `gradle:task [args]` | 运行 Gradle task |
| `shell:command` | 在项目根目录执行命令（`sh -c`；Windows 上是 `cmd /c`），额外参数变成 `$1…` |

字符串 script 保留简单的空白拆分行为。表形式 script 原样保留数组参数，并支持 `depends-on`：

```toml
[scripts.hello]
target = "Hello.java"
args = ["hello world", "say \"hi\""]
depends-on = ["codegen"]
```

`depends-on` scripts 会按声明顺序先执行；第一个失败会停止整条链。未知 script 和循环依赖会在配置阶段报错。
`args` 只对 Java 目标有效；`shell:` / `gradle:` 目标的参数直接写进命令本身。
`jrunMain("com.example.App")` 仍然可用于手写的 `JavaExec` task。

## 命令行

| 命令 | 作用 |
| --- | --- |
| `jrun init [dir]` | 创建项目：`settings.gradle.kts`、`build.gradle.kts`、`jrun.toml`、`main/Main.java`、`.gitignore` 和 Gradle wrapper |
| `jrun` | 运行 `jrun.toml` 里的 `main` |
| `jrun Hello.java [args]` | 单文件源码模式（从当前目录、项目根目录或 `main/` 解析） |
| `jrun a.b.C [args]` | classpath 模式——Spring Boot、Quarkus、Micronaut 等 |
| `jrun <script> [args]` | 运行 script；额外参数追加在后面 |
| `jrun add [--test \| --config <name>] <group:artifact[:version]>...` | 添加依赖并解析，失败自动回滚；已有 `group:artifact` 会原地升级 |
| `jrun -m <module> <command>` | 在子模块中运行命令（多模块构建） |
| `jrun build \| test \| clean \| classes \| jar \| check` | 对应的 Gradle task |
| `jrun --rebuild <target>` | 先刷新运行缓存 |
| `jrun prepare` | 刷新运行缓存（`gradle jrunInit`） |
| `jrun --version` | 打印系统启动器版本 |

系统命令会找到最近的执行项目和最近的 Gradle 构建根目录，然后带着这两个目录重入同一个已安装实现。
它不会委托给项目内启动器副本。

## `jrun` 为什么快

`jrunInit` 会把启动器需要的一切写进 `build/jrun/`：

- `<platform>/class.args` 和 `source.args`——带完整 classpath 的 `java @argfile`（没有命令行长度限制，也没有 quoting 问题）。
- `<platform>/inputs.sha256`——`jrun.toml`、`build.gradle(.kts)`、`settings.gradle(.kts)`、
  `gradle.properties` 和 `gradle/libs.versions.toml` 的内容哈希；子模块也会包含构建根目录的文件。
- `<platform>/sources.sha256`——`main/` 和 `resources/` 全部内容的内容哈希。
- 多模块构建中，两份清单还会覆盖运行时 classpath 上的其他项目（它们的构建文件和源码目录），并且
  `jrunInit` 会先构建这些模块的 jar。

启动器会重新计算或验证哈希，只有内容变化时才调用 Gradle。内容哈希能发现 mtime 漏掉的变化：删除或重命名文件、
恢复成更旧时间戳的文件、版本目录修改以及 `jrun.toml` 修改。

## 多模块构建

支持标准 Gradle 多模块构建，包括只有 settings 的容器根、嵌套项目路径和自定义项目目录：

```kotlin
// settings.gradle.kts
include("services:api")
project(":services:api").projectDir = file("custom/api")
```

```toml
# jrun.toml at the build root
[modules."services:api"]
main = "com.example.api.ApiApp"

[modules."services:api".scripts]
dev = "com.example.api.ApiApp"
```

```bash
jrun -m services:api dev   # from the root, even if the root is only a container
cd custom/api && jrun dev  # or inside the module
```

根目录 `build/jrun/modules.properties` 映射是唯一权威来源；jrun 不会按项目路径猜模块目录。
如果映射缺失，`-m` 会先在构建根目录通过不带路径的 `jrunInit` 刷新一次。模块可以依赖普通 `java-library`
项目：依赖模块修改后，下一次运行会触发重建。

## IDE 集成

- **Gradle 工具窗口**：`jrun` 分组列出 `jrunInit`，以及每个 script 对应的 `jrun<Name>` task。
- **运行配置下拉框**：`.run/jrun - <name>.run.xml`（Gradle 类型，因此 classpath 始终来自 Gradle）。
  如果 IDEA 的 *Application* 配置出现 `NoClassDefFoundError`，说明 IDE 还没有同步 Gradle 依赖——
  使用 **Reload All Gradle Projects** 或生成的运行配置。

## 生成和用户编辑的文件

| 文件 | 位置 | 说明 |
| --- | --- | --- |
| `jrun.toml` | 构建根目录 | 用户编辑的配置输入；应当提交 |
| `.run/jrun - <name>.run.xml` | 项目根目录 | 生成的 IntelliJ 运行配置 |
| `build/jrun/{win,unix}/class.args`、`source.args` | build | 生成的 `java @argfile` 元数据（按平台区分：Windows 和 WSL 可共享 `build/`） |
| `build/jrun/{win,unix}/inputs.sha256`、`sources.sha256` | build | 运行缓存的内容指纹 |
| `build/jrun/{win,unix}/input-roots`、`source-roots` | build | 后续新增输入和源码时需要扫描的 project 依赖目录 |
| `build/jrun/scripts/<name>.properties`、`<name>.args` | build | 每个 script 的元数据（kind/target/deps、固定 Java 参数） |
| `build/jrun/scripts.properties` | build | `jrun --help` 的 script 概览 |
| `build/jrun/modules.properties` | 根 build | `-m` 的模块映射 |
| `jrun`、`jrun.bat` | 项目根目录 | 只有 `launchers` 显式请求时才生成；绝不自动删除 |

`build/` 里的内容都会由 `jrunInit` 重建；`clean` 后下一次 `jrun` 会重新生成。

## 配置概览

| TOML 设置 | 默认值 | 含义 |
| --- | --- | --- |
| `main` | – | 不带参数执行 `jrun` 时运行的目标 |
| `[scripts]` | 空 | 字符串 scripts |
| `[scripts.<name>]` | – | 带 `target`、`args`、`depends-on` 的表形式 scripts |
| `launchers` | 缺省 | 可选兼容逃生门；生成项目内 `bash` 和/或 `cmd` 启动器 |
| `generate-intellij-runs` | `true` | 生成 `.run/*.run.xml` |
| `task-prefix` | `"jrun"` | 生成 task 的前缀；为空时 task 名与 script 名相同 |
| `[modules.<path>]` | 空 | 构建根目录里的按模块配置 |

完整 schema、迁移表和多模块示例见 [docs/usage.zh-CN.md](docs/usage.zh-CN.md)。

## 兼容性

| 组合 | 状态 |
| --- | --- |
| Gradle 9.8.2 + JDK 25 / 21 | ✅ 已测试 |
| Gradle 8.14.3 + JDK 21 | ✅ 已测试（每周 CI matrix） |
| Gradle < 8.14 | ⚠️ 未测试，插件会打印警告 |
| Linux、macOS（x86_64 / arm64）、Windows（CMD、PowerShell、Git Bash）、WSL | ✅ |

插件按 Java 17 编译，并使用很小的 tomlj parser 依赖读取 `jrun.toml`。

## 已知限制

- `args` 只对 Java 目标有效。
- Windows 上，`shell:` 命令里的 `!` 会被 CMD delayed expansion 吞掉。
- `jrun.bat` 能发现已记录构建输入的内容变化，但不能发现所有新建构建文件——新增这类文件后请用
  `jrun --rebuild`。class 模式每次运行前都会调用 `gradlew jrunInit`（增量），因此源码能保持新鲜。
- shebang 脚本不能放在 `main/`；请在源码根目录外使用 `#!/usr/bin/env -S jrun`。
- `jrunInit`、`jrunAdd`、`jrunResolve` 目前还不兼容 configuration cache。
- 字符串 script 的参数按空白拆分——带空格参数请使用表形式。
- 运行行为跟随系统安装版本。旧的项目内启动器版本固定模型已经移除。

## Portal 发布前使用

使用指向本仓库 checkout 的 composite build：

```kotlin
// settings.gradle.kts
pluginManagement {
    includeBuild("../jrun-gradle-plugin")
}
```

`JRUN_PLUGIN_DIR=../jrun-gradle-plugin jrun init demo` 会自动写入这段配置。不要为此使用 `mavenLocal()`：
它的位置来自 `~/.m2/settings.xml`，IntelliJ 的 Gradle sync 经常解析不到
（`Plugin [id: 'com.archforge.jrun'] was not found`）。

## 开发

```bash
./gradlew build              # compile, all tests, validatePlugins
./gradlew test --tests '*JrunLauncherFunctionalTest*'
./gradlew jrunDist           # GitHub release assets in build/dist
```

| 测试类 | 类型 | 覆盖 |
| --- | --- | --- |
| `JrunTomlParserTest` | unit | TOML schema、模块 key、错误 |
| `ScriptResolverTest` | unit | script 类型、旧空白拆分、数组参数、depends-on 校验和环、名称 |
| `BuildFileEditorTest` | unit | `jrun add` 编辑：KTS / Groovy、嵌套块、字符串和注释、升级、CRLF、注入防护 |
| `InputsFingerprintTest` | unit | 指纹格式、顺序、构建根文件、project 依赖 |
| `JrunPluginFunctionalTest` | TestKit | 目录、可选启动器、argfile、task、IDEA 配置、Kotlin / Groovy / Spring Boot 共存 |
| `JrunCliFunctionalTest` | TestKit | `jrunAdd`、`jrunResolve`、模块映射 |
| `JrunScriptFunctionalTest` | bash | 单文件模式、参数传递 |
| `JrunLauncherFunctionalTest` | bash | 系统入口、缓存失效、JVM 参数、shebang、scripts、`add`、`init`、`-m`、模块依赖 |
| `JrunInstallerTest` | bash | 用构建产物测试 `install.sh`、checksum 篡改 |
| `JrunBatFunctionalTest` | cmd | 通过系统 `jrun.bat` 跑同类路径（仅 Windows CI） |

测试共享持久的 TestKit home（`~/.gradle/jrun-testkit`，CI 会缓存）。发布：修改 `version`，
然后 `git tag v<version> && git push origin v<version>`——`release` workflow 会构建、测试并发布带全部
installer 资产的 GitHub release。见 [`docs/PUBLISHING.md`](docs/PUBLISHING.md)。

## License

[MIT](LICENSE) © 2026 sofn
