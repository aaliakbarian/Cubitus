package org.cubitus.server.ddl;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.xml.namespace.QName;

/** A request-independent definition tree; expanded names and ordered children are retained. */
public record AsslElement(QName name, Map<QName, String> attributes, String text, List<AsslElement> children) {
    public AsslElement {
        Objects.requireNonNull(name);
        attributes = Map.copyOf(attributes);
        Objects.requireNonNull(text);
        children = List.copyOf(children);
    }
}
