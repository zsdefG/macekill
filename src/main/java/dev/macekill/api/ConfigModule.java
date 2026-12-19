package dev.macekill.api;

import com.google.gson.JsonObject;

/**
 * One module's configuration codec, implemented and registered in that module's own project.
 *
 * <p>The engine owns parsing, validation, diffing, backups, schema checks and rollback; a module
 * only declares its identity, how to export/import its content, and how to validate/migrate its
 * schema. {@link #schemaVersion()} starts at 1; when a module bumps it, older files are passed to
 * {@link #migrate(JsonObject, int)} on a copy before validation/import. Newer files than the module
 * supports are rejected instead of being partially read.</p>
 */
public interface ConfigModule {

    /** Stable key used inside files, matching the NightX tab id. */
    String id();

    /** Human-readable name shown in chat and in the MaceGUI config screen. */
    String displayName();

    /** Current content schema version for this module; bump when migrating a shape change. */
    default int schemaVersion() {
        return 1;
    }

    /**
     * Migrates a copy of {@code content} written with {@code fromVersion} up to
     * {@link #schemaVersion()}. The engine adds {@code schemaVersion} afterwards; mutating the
     * supplied object is expected.
     */
    default void migrate(JsonObject content, int fromVersion) {
    }

    /**
     * Validates a prepared content object before preview/apply. Must throw
     * {@link IllegalArgumentException} with a user-facing message when malformed.
     */
    default void validateContent(JsonObject content) {
    }

    /** Builds the module's content object ({@code {"settings": ...}} plus any extras). */
    JsonObject exportContent();

    /**
     * Applies this module's content object to the live settings.
     *
     * @return number of entries applied (non-negative)
     * @throws IllegalArgumentException with a user-facing message when the content is malformed
     */
    int importContent(JsonObject content);
}
