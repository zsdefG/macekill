package dev.macekill.api;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Crash-safe small-file persistence shared by the host configs and the add-ons that write JSON
 * next to them.
 *
 * <p>Writing straight over the destination ({@code Files.newBufferedWriter(path)}) truncates it
 * first: a crash, a killed JVM or a full disk in between leaves a zero-byte or half-written JSON
 * file, and the loader then silently falls back to defaults - losing every setting. The new
 * contents go to a sibling {@code .tmp} file which is moved over the destination with an atomic
 * rename when the file system supports it (NTFS and ext4 do), so a reader sees either the old file
 * or the new one, never a torn one. On file systems without atomic rename the move falls back to a
 * plain replace; the temporary file is always cleaned up on failure.</p>
 */
public final class ConfigIo {

    private ConfigIo() {
    }

    /**
     * Writes {@code content} to {@code target} via a sibling temporary file and an atomic move.
     *
     * @throws IOException when the temporary file cannot be written or moved into place
     */
    public static void writeString(Path target, String content) throws IOException {
        Path parent = target.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
        try {
            try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                writer.write(content);
            }
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException notSupported) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // Best effort: a leftover .tmp is harmless, next save overwrites it.
            }
        }
    }
}
