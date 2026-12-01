package org.cubitus.server.ddl;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

public record AsslObjectPath(List<Segment> segments) {
    public record Segment(AsslObjectType type, String id) {
        public Segment {
            Objects.requireNonNull(type);
            if (id == null || id.isBlank()) throw new AsslParseException(AsslParseException.Category.CLIENT, "ID is required");
        }
    }
    public AsslObjectPath {
        segments = List.copyOf(segments);
        if (segments.isEmpty()) throw new AsslParseException(AsslParseException.Category.CLIENT, "Object path is required");
        AsslObjectType parent = null;
        for (Segment segment : segments) {
            if (!segment.type().acceptsParent(parent))
                throw new AsslParseException(AsslParseException.Category.CLIENT, "Invalid Object hierarchy");
            parent = segment.type();
        }
    }
    public Segment last() { return segments.get(segments.size() - 1); }
    public Optional<String> databaseId() {
        return segments.get(0).type() == AsslObjectType.DATABASE ? Optional.of(segments.get(0).id()) : Optional.empty();
    }
    public AsslObjectPath child(AsslObjectType type, String id) {
        var copy = new ArrayList<>(segments);
        copy.add(new Segment(type, id));
        return new AsslObjectPath(copy);
    }
}
