package org.cubitus.server.ddl;

/** Safe, stable client fault; messages must never include supplied scalar values. */
public final class AsslParseException extends IllegalArgumentException {
    public enum Category { CLIENT, UNSUPPORTED_FEATURE, ALREADY_EXISTS, NOT_FOUND, DEPENDENCY, BOOTSTRAP_PROTECTED }
    private final Category category;
    public AsslParseException(Category category, String message) {
        super(message);
        this.category = java.util.Objects.requireNonNull(category);
    }
    public Category category() { return category; }
}
