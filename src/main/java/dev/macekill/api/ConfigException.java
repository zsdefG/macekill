package dev.macekill.api;

/**
 * Configuration failure whose message is written for direct display in chat and the MaceGUI
 * config screen. Shared by the pure {@link ConfigEngine} and the MaceApi facade.
 */
public final class ConfigException extends RuntimeException {
    public ConfigException(String message) {
        super(message);
    }
}
