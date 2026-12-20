package me.majhrs16.suite.storage;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/** File helpers shared by the storage backend and its bootstrap. */
final class StorageFiles {

    private StorageFiles() {
    }

    static Path temporarySibling(Path target) {
        String name = target.getFileName().toString();
        return target.resolveSibling("." + name + ".tmp-" + UUID.randomUUID());
    }

    static void atomicMove(Path source, Path target) {
        try {
            Files.move(source, target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException failure) {
            throw new StorageException(target,
                    "el sistema de archivos no soporta escritura atómica", failure);
        } catch (IOException failure) {
            throw new StorageException(target, "no se pudo confirmar la escritura", failure);
        }
    }

    static void writeAtomically(Path target, String content) {
        Path temp = temporarySibling(target);
        try {
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            Files.writeString(temp, content, java.nio.charset.StandardCharsets.UTF_8);
            atomicMove(temp, target);
        } catch (IOException failure) {
            throw new StorageException(target, "no se pudo escribir el archivo", failure);
        } finally {
            deleteQuietly(temp);
        }
    }

    static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // Best-effort cleanup of an unpublished temporary file.
        }
    }

    static void deleteTree(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (var stream = Files.walk(root)) {
            stream.sorted(java.util.Comparator.reverseOrder()).forEach(StorageFiles::deleteQuietly);
        } catch (IOException ignored) {
            // Best-effort cleanup of a staging directory.
        }
    }
}
