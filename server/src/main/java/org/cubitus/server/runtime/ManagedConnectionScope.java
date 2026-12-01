package org.cubitus.server.runtime;

import java.util.Optional;
import org.cubitus.server.model.ManagedModel;

/** Bounds managed Mondrian connections and generation leases to one XMLA request. */
public interface ManagedConnectionScope {
    Scope openConnectionScope();

    interface Scope extends AutoCloseable {
        /** Public model paired with the connection opened for this request, if any. */
        default Optional<ManagedModel> publicModel(String catalog) { return Optional.empty(); }
        @Override void close();
    }
}
