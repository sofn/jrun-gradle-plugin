# jrun vs Jbang vs `gradlew run`

[中文](comparison.zh-CN.md) · [README](../README.md) · [Usage](usage.md)

jrun is a Gradle plugin plus a system command that reads the build-root `jrun.toml`. It does not replace Gradle;
it makes the everyday loop ("write a file, run it, add a dependency, run it again") feel like uv or cargo, while
the build stays a normal Gradle build that every IDE and CI understands.

## Comparison

| | jrun | Jbang | `gradlew run` (application plugin) | Maven `exec:java` |
| --- | --- | --- | --- | --- |
| Underneath | standard Gradle plugin + system command | its own resolver and cache | Gradle | Maven |
| Where dependencies live | `dependencies {}` in `build.gradle.kts` | `//DEPS` comments in the source | build script | `pom.xml` |
| Runtime configuration | root `jrun.toml` | source comments / catalogs | build script | `pom.xml` |
| Source layout | flat `main/`, `test/` | single files anywhere | `src/main/java` | `src/main/java` |
| Run a single file | `jrun Hello.java` (JDK source launcher, no `.class` files) | `jbang Hello.java` | no | no |
| Named commands | `jrun dev` (array args, `shell:`, `depends-on`) | aliases / catalogs | custom tasks | profiles / executions |
| Add a dependency | `jrun add g:a:v` (resolved, rolled back on failure) | edit `//DEPS` | edit the build script | edit the pom |
| New project | `jrun init` (Gradle wrapper included) | `jbang init` | `gradle init` | `mvn archetype:generate` |
| Re-run without changes | no Gradle start-up: `java @argfile` directly | cached jar | Gradle configuration phase every time | Maven start-up every time |
| Frameworks that scan the classpath (Spring Boot …) | classpath mode | yes | yes | yes |
| IDE | standard Gradle import + generated run configurations | IDE plugin / `jbang edit` | native | native |
| Multi-module | system command in modules, `-m` from a container root | not its goal | native | native |
| Launcher versioning | follows the installed system command | follows Jbang | follows `gradlew` / build plugins | follows Maven / plugins |

## When not to use jrun

1. **Large multi-module, multi-team repositories.** The flat layout and root `jrun.toml` are one more convention
   on top of Gradle. At that scale convention plugins with the standard layout scale better; `-m` helps, but it is
   not a monorepo tool.
2. **Teams that need the official, documented paths.** Onboarding material, compliance rules and tools that assume
   `src/main/java` (some static analysis, coverage and archetype tooling) work best with the standard layout.
3. **Libraries published to Maven Central.** It works, but contributors expect the standard layout; plain Gradle is
   the clearer choice.
4. **One-off single-file scripts without any build file**, where you would rather keep the dependencies in the
   source: Jbang is the better fit.
5. **Builds that rely on the configuration cache or isolated projects.** `jrunInit`, `jrunAdd` and `jrunResolve`
   are not compatible with them yet.
6. **Teams that require launcher behavior to be pinned per checkout.** jrun follows the installed system command;
   it no longer uses the project-local launcher pinning model.

If none of these apply — small services, tools, prototypes, Spring Boot or Quarkus apps that one person or a small
team owns — jrun removes most of the ceremony without leaving Gradle.
