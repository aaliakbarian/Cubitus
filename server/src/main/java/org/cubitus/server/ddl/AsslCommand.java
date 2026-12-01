package org.cubitus.server.ddl;

import java.util.Objects;
import java.util.Optional;

public sealed interface AsslCommand permits AsslCommand.Create, AsslCommand.Alter, AsslCommand.Delete {
    String namespace();
    AsslObjectPath target();
    enum ObjectExpansion { ObjectProperties, ExpandFull }
    record Create(String namespace, AsslObjectPath target, Optional<AsslObjectPath> parentObject,
        boolean allowOverwrite, AsslElement definition) implements AsslCommand {
        public Create {
            Objects.requireNonNull(namespace); Objects.requireNonNull(target);
            Objects.requireNonNull(parentObject); Objects.requireNonNull(definition);
        }
    }
    record Alter(String namespace, AsslObjectPath target, boolean allowCreate,
        ObjectExpansion objectExpansion, AsslElement definition) implements AsslCommand {
        public Alter {
            Objects.requireNonNull(namespace); Objects.requireNonNull(target);
            Objects.requireNonNull(objectExpansion); Objects.requireNonNull(definition);
        }
    }
    record Delete(String namespace, AsslObjectPath target) implements AsslCommand {
        public Delete { Objects.requireNonNull(namespace); Objects.requireNonNull(target); }
    }
}
