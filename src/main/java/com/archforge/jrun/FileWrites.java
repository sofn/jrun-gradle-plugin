package com.archforge.jrun;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.Set;

/** 内容不变就不写：不触碰 mtime，避免破坏构建缓存或触发无谓的重编译。 */
final class FileWrites {

    private FileWrites() {
    }

    static void writeIfChanged(Path path, String content) throws IOException {
        byte[] data = content.getBytes(StandardCharsets.UTF_8);
        if (Files.exists(path) && Arrays.equals(Files.readAllBytes(path), data)) {
            return;
        }
        Files.createDirectories(path.getParent());
        Files.write(path, data);
    }

    /** 优先换成新 inode，让正在执行的旧脚本继续读旧文件；平台不允许时才退化为原地写。 */
    static void writeAtomicallyIfChanged(Path path, String content) throws IOException {
        byte[] data = content.getBytes(StandardCharsets.UTF_8);
        if (Files.exists(path) && Arrays.equals(Files.readAllBytes(path), data)) {
            return;
        }
        Files.createDirectories(path.getParent());
        Path temp = Files.createTempFile(path.getParent(), "." + path.getFileName().toString(), ".tmp");
        try {
            Files.write(temp, data);
            copyPosixPermissions(path, temp);
            try {
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException atomicFailure) {
                try {
                    Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException moveFailure) {
                    // Windows 上目标可能被 CMD 以不允许删除的方式打开；退化为旧的原地写入行为
                    Files.write(path, data);
                }
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void copyPosixPermissions(Path source, Path target) throws IOException {
        try {
            Set<PosixFilePermission> permissions = Files.exists(source)
                    ? Files.getPosixFilePermissions(source)
                    : PosixFilePermissions.fromString("rw-r--r--");
            Files.setPosixFilePermissions(target, permissions);
        } catch (UnsupportedOperationException ignored) {
            // Windows 没有 POSIX 权限视图
        }
    }
}
