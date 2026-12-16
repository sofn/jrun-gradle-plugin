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
