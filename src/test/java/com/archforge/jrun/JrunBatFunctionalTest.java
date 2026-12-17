package com.archforge.jrun;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * jrun.bat 端到端（CMD），只在 Windows 上运行（CI 的 windows-latest）。
 *
 * <p>每个用例先用 TestKit 跑 jrunInit 准备缓存，再放一个假 gradlew.bat：它把调用参数记到
 * gradle-calls.log，jrunResolve 一律失败（用来验证 add 的回滚），其余调用成功。
 */
@EnabledOnOs(OS.WINDOWS)
class JrunBatFunctionalTest extends AbstractJrunTest {

    private Path systemBat() {
        try {
            Path target = projectDir.resolve("bin/jrun.bat");
            Files.createDirectories(target.getParent());
            Files.writeString(target, LauncherGenerator.render("jrun.bat")
                    .replace("\r\n", "\n").replace("\n", "\r\n"), StandardCharsets.UTF_8);
            return target;
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private ProcessResult bat(Path cwd, Map<String, String> env, String... args) {
        List<String> command = new ArrayList<>(List.of("cmd", "/c", systemBat().toString()));
        command.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(command).directory(cwd.toFile()).redirectErrorStream(true);
        pb.environment().put("JAVA_HOME", System.getProperty("java.home"));
        pb.environment().putAll(env);
        try {
            Process process = pb.start();
            String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(process.waitFor(120, TimeUnit.SECONDS), "jrun.bat timed out:\n" + out);
            return new ProcessResult(process.exitValue(), out);
        } catch (IOException e) {
            throw new AssertionError(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private void project(String configContent) {
        settings("bat");
        buildScript("plugins { id 'com.archforge.jrun' }\n");
        config(configContent);
        write("main/Hello.java", """
                public class Hello {
                    public static void main(String[] args) {
                        System.out.println("HELLO");
                        for (String a : args) {
                            System.out.println("ARG=[" + a + "]");
                        }
                        System.out.println("PROP_B=" + System.getProperty("jrun.b"));
                    }
                }
                """);
        runner("jrunInit").build();
        write("gradlew.bat", "@echo off\r\necho %* >> \"%~dp0gradle-calls.log\"\r\n"
                + "echo %* | findstr /c:\"jrunResolve\" >nul && exit /b 1\r\nexit /b 0\r\n");
    }

    @Test
    void namedScriptsKeepArrayArgumentsAndHonourJrunOpts() {
        project("""
                [scripts.greet]
                target = "Hello"
                args = ["--greeting=hello world"]
                """);

        ProcessResult r = bat(projectDir, Map.of("JRUN_OPTS", "-Djrun.b=jrun"), "greet", "extra");
        assertEquals(0, r.exitCode(), r.output());
        assertTrue(r.output().contains("ARG=[--greeting=hello world]"), r.output());
        assertTrue(r.output().contains("ARG=[extra]"), r.output());
        assertTrue(r.output().contains("PROP_B=jrun"), r.output());
    }

    @Test
    void dependsOnRunsShellScriptsFirst() {
        project("""
                [scripts.first]
                target = "shell:echo FIRST"

                [scripts.all]
                target = "Hello"
                depends-on = ["first"]
                """);

        String out = bat(projectDir, Map.of(), "all").output();
        int first = out.indexOf("FIRST");
        assertTrue(first >= 0 && first < out.indexOf("HELLO"), out);
    }

    @Test
    void changedBuildInputsRefreshTheCache() throws IOException {
        project("");
        Files.writeString(projectDir.resolve("build.gradle"), read("build.gradle") + "// touched\n");

        bat(projectDir, Map.of(), "Hello.java");
        assertTrue(read("gradle-calls.log").contains("jrunInit"), read("gradle-calls.log"));
    }

    @Test
    void addRestoresTheBuildScriptWhenResolutionFails() {
        project("");
        String original = read("build.gradle");

        ProcessResult r = bat(projectDir, Map.of(), "add", "com.example:nope:1.0");
        assertNotEquals(0, r.exitCode(), r.output());
        assertEquals(original, read("build.gradle"));
    }

    @Test
    void dashMRunsTheModuleThroughTheSystemLauncher() {
        write("settings.gradle", "rootProject.name = 'multi'\ninclude 'app'\n");
        buildScript("plugins { id 'com.archforge.jrun' }\n");
        write("app/build.gradle", "plugins { id 'com.archforge.jrun' }\n");
        config("""
                [modules.app.scripts]
                dev = "Hello.java"
                """);
        write("app/main/Hello.java",
                "public class Hello { public static void main(String[] a) { System.out.println(\"APP_MODULE\"); } }\n");
        runner("jrunInit").build();

        ProcessResult r = bat(projectDir, Map.of(), "-m", "app", "dev");
        assertEquals(0, r.exitCode(), r.output());
        assertTrue(r.output().contains("APP_MODULE"), r.output());
    }

    @Test
    void dashMRefreshesTheModuleMapWhenItIsMissing() throws IOException {
        write("settings.gradle", "rootProject.name = 'multi'\ninclude 'app'\n"
                + "project(':app').projectDir = file('services/app')\n");
        buildScript("plugins { id 'com.archforge.jrun' }\n");
        write("services/app/build.gradle", "plugins { id 'com.archforge.jrun' }\n");
        config("""
                [modules.app.scripts]
                dev = "Hello.java"
                """);
        write("services/app/main/Hello.java",
                "public class Hello { public static void main(String[] a) { System.out.println(\"APP_MODULE\"); } }\n");
        runner("jrunInit").build();
        Files.delete(projectDir.resolve("build/jrun/modules.properties"));
        write("gradlew.bat", "@echo off\r\n"
                + "echo %* >> \"%~dp0gradle-calls.log\"\r\n"
                + "echo %* | findstr /c:\"jrunInit\" >nul\r\n"
                + "if errorlevel 1 exit /b 0\r\n"
                + "if not exist \"%~dp0build\\jrun\" mkdir \"%~dp0build\\jrun\"\r\n"
                + "(echo :app=services/app) > \"%~dp0build\\jrun\\modules.properties\"\r\n"
                + "(echo app=services/app) >> \"%~dp0build\\jrun\\modules.properties\"\r\n"
                + "exit /b 0\r\n");

        ProcessResult r = bat(projectDir, Map.of(), "-m", "app", "dev");

        assertEquals(0, r.exitCode(), r.output());
        assertTrue(r.output().contains("APP_MODULE"), r.output());
        assertTrue(read("gradle-calls.log").contains("jrunInit"), read("gradle-calls.log"));
    }

    /** CMD 不逐文件重算 sources；有 project 依赖时，.java 源码模式也必须先刷新依赖 jar。 */
    @Test
    void javaSourceModeWithProjectDependenciesRefreshesBeforeRunning() {
        write("settings.gradle", "rootProject.name = 'multi'\ninclude 'app', 'lib'\n");
        buildScript("plugins { id 'com.archforge.jrun' }\n");
        write("lib/build.gradle", "plugins { id 'java-library' }\n");
        write("lib/src/main/java/lib/Greeter.java",
                "package lib; public class Greeter { public static String greet() { return \"FROM_LIB\"; } }\n");
        write("app/build.gradle", "plugins { id 'com.archforge.jrun' }\n"
                + "dependencies { implementation project(':lib') }\n");
        write("app/main/Hello.java",
                "public class Hello { public static void main(String[] a) { System.out.println(\"HELLO\"); } }\n");
        runner("jrunInit").build();
        write("gradlew.bat", "@echo off\r\necho %* >> \"%~dp0gradle-calls.log\"\r\nexit /b 0\r\n");

        ProcessResult r = bat(projectDir, Map.of(), "-m", "app", "Hello.java");

        assertEquals(0, r.exitCode(), r.output());
        assertTrue(read("gradle-calls.log").contains("jrunInit"), read("gradle-calls.log"));
    }


    @Test
    void globalBatRunsAProjectWithoutAnyProjectLocalLauncher() {
        project("");
        assertFalse(exists("jrun.bat"), "the plugin must not generate a project launcher by default");
        write("jrun.bat", "@echo off\r\necho STALE_PROJECT_LAUNCHER\r\nexit /b 42\r\n");

        ProcessResult r = bat(projectDir, Map.of(), "Hello");

        assertEquals(0, r.exitCode(), r.output());
        assertTrue(r.output().contains("HELLO"), r.output());
        assertFalse(r.output().contains("STALE_PROJECT_LAUNCHER"), r.output());
    }

    @Test
    void firstGlobalRunCreatesTheMinimalRootToml() {
        settings("auto-config");
        minimalBuild();
        write("main/Hello.java",
                "public class Hello { public static void main(String[] a) { System.out.println(\"HELLO\"); } }\n");
        write("gradlew.bat", "@echo off\r\n"
                + "if not exist build\\jrun\\win mkdir build\\jrun\\win\r\n"
                + "(echo --class-path) > build\\jrun\\win\\class.args\r\n"
                + "(echo \"\") >> build\\jrun\\win\\class.args\r\n"
                + "(echo --class-path) > build\\jrun\\win\\source.args\r\n"
                + "(echo \"\") >> build\\jrun\\win\\source.args\r\n"
                + "(echo --source) >> build\\jrun\\win\\source.args\r\n"
                + "(echo 17) >> build\\jrun\\win\\source.args\r\n"
                + "type nul > build\\jrun\\win\\input-roots\r\n"
                + "exit /b 0\r\n");

        ProcessResult r = bat(projectDir, Map.of(), "Hello.java");

        assertEquals(0, r.exitCode(), r.output());
        assertTrue(r.output().contains("HELLO"), r.output());
        assertTrue(read("jrun.toml").contains("main = \"Main\""), read("jrun.toml"));
    }

    @Test
    void dashMWorksFromAContainerRootWithCustomModuleDirs() {
        write("settings.gradle", "rootProject.name = 'multi'\ninclude 'services:app'\n"
                + "project(':services:app').projectDir = file('custom/app')\n");
        write("services/.keep", "");
        write("custom/app/build.gradle", "plugins { id 'com.archforge.jrun' }\n");
        write("custom/app/main/App.java",
                "public class App { public static void main(String[] a) { System.out.println(\"APP_MODULE\"); } }\n");
        config("""
                [modules."services:app".scripts]
                dev = "App"
                """);
        runner("jrunInit").build();

        ProcessResult r = bat(projectDir, Map.of(), "-m", "services:app", "dev");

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

        ProcessResult r = bat(projectDir.resolve("app"), Map.of(), "dev");

        assertEquals(0, r.exitCode(), r.output());
        assertTrue(r.output().contains("MODULE_DIRECT"), r.output());
    }

    @Test
    void initRefusesASettingsOnlyGradleBuild() {
        write("settings.gradle", "rootProject.name = 'container'\n");

        ProcessResult r = bat(projectDir, Map.of(), "init");

        assertNotEquals(0, r.exitCode(), r.output());
    }

    @Test
    void aSettingsOnlyRootRejectsDirectExecution() {
        write("settings.gradle", "rootProject.name = 'container'\n");

        ProcessResult r = bat(projectDir, Map.of(), "Hello");

        assertNotEquals(0, r.exitCode(), r.output());
        assertTrue(r.output().contains("-m"), r.output());
    }

    @Test
    void aRootWithoutThePluginGetsAClearModuleError() {
        write("settings.gradle", "rootProject.name = 'plain'\n");
        write("build.gradle", "plugins { id 'java' }\n");
        write("gradlew.bat", "@echo off\r\nexit /b 0\r\n");

        ProcessResult r = bat(projectDir, Map.of(), "Hello");

        assertNotEquals(0, r.exitCode(), r.output());
        assertTrue(r.output().contains("com.archforge.jrun"), r.output());
        assertTrue(r.output().contains("-m"), r.output());
    }

    @Test
    void initRefusesToOverwriteAnExistingRootToml() {
        write("jrun.toml", "main = \"KeepMe\"\n");

        ProcessResult r = bat(projectDir, Map.of(), "init", ".");

        assertNotEquals(0, r.exitCode(), r.output());
        assertEquals("main = \"KeepMe\"\n", read("jrun.toml"));
    }

    @Test
    void theGlobalLauncherPrintsItsVersionAndScaffolds() throws IOException {
        Path bin = Files.createDirectories(projectDir.resolve("bin"));
        Files.writeString(bin.resolve("jrun.bat"),
                LauncherGenerator.render("jrun.bat").replace("\r\n", "\n").replace("\n", "\r\n"));
        assertEquals("jrun " + JrunVersion.get(), bat(bin, Map.of(), "--version").output().trim());

        ProcessResult init = bat(bin, Map.of("JRUN_HOME", projectDir.resolve("data").toString()), "init",
                projectDir.resolve("demo").toString());
        assertEquals(0, init.exitCode(), init.output());
        assertTrue(read("demo/build.gradle.kts").contains("version \"" + JrunVersion.get() + "\""));
        assertTrue(exists("demo/main/Main.java") && exists("demo/jrun.toml"));
        assertFalse(exists("demo/jrun.bat"));
        assertFalse(read("demo/main/Main.java").isBlank());
    }
}
