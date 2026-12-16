package com.archforge.jrun;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import org.gradle.api.Project;

/** 仅在 jrun.toml 显式配置时生成项目内启动器，并写出模块目录映射。 */
final class LauncherGenerator {

    static final String VERSION_PLACEHOLDER = "@JRUN_VERSION@";

    private LauncherGenerator() {
    }

    static void generate(Project project, List<String> configuredLaunchers) throws IOException {
        Set<String> requested = configuredLaunchers.stream()
                .map(s -> s.toLowerCase(Locale.ROOT).trim())
                .collect(Collectors.toSet());
        Path root = project.getProjectDir().toPath();

        // 默认什么启动器都不生成；显式配置才写。旧版残留的 jrun / jrun.bat 绝不主动删除。
        if (requested.contains("bash")) {
            writeLauncher(project, root.resolve("jrun"), "jrun.sh", false);
        }
        if (requested.contains("cmd")) {
            writeLauncher(project, root.resolve("jrun.bat"), "jrun.bat", true);
        }

        // 清理旧版本升级后遗留的文件（jrun.ps1 启动器、jrun.json 清单都已移除）
        Files.deleteIfExists(root.resolve("jrun.ps1"));
        Files.deleteIfExists(root.resolve("jrun.json"));
    }

    /** build/jrun/modules.properties：项目路径和项目名 → 相对目录（只列出应用了 jrun 的子项目）。 */
    static void writeModulesMap(Project root) throws IOException {
        Path rootDir = root.getProjectDir().toPath();
        StringBuilder map = new StringBuilder();
        root.getSubprojects().stream()
                .filter(p -> p.getPluginManager().hasPlugin("com.archforge.jrun"))
                .sorted(Comparator.comparing(Project::getPath))
                .forEach(p -> {
                    String dir = rootDir.relativize(p.getProjectDir().toPath()).toString()
                            .replace(File.separatorChar, '/');
                    map.append(p.getPath()).append('=').append(dir).append('\n');
                    map.append(p.getName()).append('=').append(dir).append('\n');
                });
        FileWrites.writeIfChanged(root.getLayout().getBuildDirectory().get().getAsFile().toPath()
                .resolve(RuntimeMetadataWriter.OUTPUT_DIR).resolve("modules.properties"), map.toString());
    }

    /** 启动器模板 → 最终内容（换行统一为 LF，替换版本号）；.bat 的 CRLF 由写入方处理。 */
    static String render(String resourceName) throws IOException {
        String content = readResource("/jrun/" + resourceName).replace("\r\n", "\n");
        return content.replace(VERSION_PLACEHOLDER, JrunVersion.get());
    }

    private static void writeLauncher(Project project, Path target, String resourceName,
                                      boolean crlf) throws IOException {
        String content = render(resourceName);

        // .bat 必须保持纯 ASCII：Windows 控制台默认代码页常常是 GBK/CP936，
        // UTF-8 中文会乱码，甚至破坏命令解析。这里做一道运行期防护。
        if (crlf && content.chars().anyMatch(c -> c > 0x7F)) {
            project.getLogger().warn(
                    "[jrun] {} contains non-ASCII characters; a GBK console may garble them. "
                            + "Keep .bat launcher templates ASCII-only.", resourceName);
        }
        if (crlf) {
            content = content.replace("\n", "\r\n");
        }
        FileWrites.writeAtomicallyIfChanged(target, content);
        if (!crlf) {
            File file = target.toFile();
            if (!file.canExecute()) {
                file.setExecutable(true, false);
            }
        }
    }

    private static String readResource(String path) throws IOException {
        try (InputStream in = LauncherGenerator.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IOException("插件资源缺失: " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
