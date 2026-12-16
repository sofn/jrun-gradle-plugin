package com.archforge.jrun;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FileWritesTest {

    @TempDir
    Path dir;

    /** 启动器正在执行时会被 Gradle 重新生成：原子替换必须让已打开的文件继续读旧内容。 */
    @Test
    void atomicReplacementKeepsTheOldInodeReadable() throws Exception {
        Assumptions.assumeTrue(dir.getFileSystem().supportedFileAttributeViews().contains("posix"));
        Path file = dir.resolve("jrun");
        Files.writeString(file, "old content\n", StandardCharsets.UTF_8);

        try (InputStream alreadyOpen = Files.newInputStream(file)) {
            FileWrites.writeAtomicallyIfChanged(file, "new content\n");
            assertEquals("old content\n", new String(alreadyOpen.readAllBytes(), StandardCharsets.UTF_8));
        }
        assertEquals("new content\n", Files.readString(file, StandardCharsets.UTF_8));
    }

    /** 原子替换不能借临时文件的 0600 权限覆盖原启动器权限。 */
    @Test
    void atomicReplacementKeepsPosixPermissions() throws Exception {
        Assumptions.assumeTrue(dir.getFileSystem().supportedFileAttributeViews().contains("posix"));
        Path file = dir.resolve("jrun");
        Files.writeString(file, "old\n", StandardCharsets.UTF_8);
        Set<PosixFilePermission> permissions = PosixFilePermissions.fromString("rw-rw-r--");
        Files.setPosixFilePermissions(file, permissions);

        FileWrites.writeAtomicallyIfChanged(file, "new\n");

        assertEquals(permissions, Files.getPosixFilePermissions(file));
    }

}
