package org.cubitus.server.metadata.jdbc;

import java.util.*;
import org.cubitus.server.metadata.ManagedDatabase;
import org.cubitus.server.model.*;
import org.cubitus.server.model.security.*;
import org.cubitus.server.runtime.*;

/** Read-only PostgreSQL authority for current managed runtime generations. */
public final class JdbcManagedRuntimeStore implements ManagedSchemaRegistry.Authority {
    private final MetadataTransactionManager transactions;
    private final JdbcManagedDatabaseRepository databases;
    private final ManagedModelRepository models;
    private final ManagedSecurityRepository security;
    private final ModelCompiler compiler;

    @FunctionalInterface public interface ModelCompiler {
        CompiledModel compile(ManagedModel model, long modelVersion, List<ManagedRole> roles);
    }

    public JdbcManagedRuntimeStore(MetadataTransactionManager transactions,
        JdbcManagedDatabaseRepository databases, ManagedModelRepository models,
        ManagedSecurityRepository security, ModelCompiler compiler) {
        this.transactions = Objects.requireNonNull(transactions); this.databases = Objects.requireNonNull(databases);
        this.models = Objects.requireNonNull(models); this.security = Objects.requireNonNull(security);
        this.compiler = Objects.requireNonNull(compiler);
    }

    public List<UUID> databaseIds() {
        return transactions.read(connection -> databases.list(connection).stream().map(ManagedDatabase::id).toList());
    }
    @Override public Optional<ManagedSchemaRegistry.CurrentState> current(UUID databaseId) {
        return transactions.read(connection -> databases.findById(connection, databaseId).map(
            database -> new ManagedSchemaRegistry.CurrentState(database.currentGenerationId(), database.id(),
                database.name(), database.modelVersion(), database.securityVersion(), database.queryable())));
    }
    public Optional<UUID> resolveCatalog(String catalogName) {
        if (catalogName == null || catalogName.isBlank()) return Optional.empty();
        return transactions.read(connection -> databases.findByName(connection, catalogName).map(ManagedDatabase::id));
    }
    public long currentSecurityVersion(UUID databaseId) {
        return transactions.read(connection -> databases.findById(connection, databaseId)
            .orElseThrow(ManagedSchemaRegistry.UnknownDatabaseException::new).securityVersion());
    }
    @Override public ManagedGeneration rebuild(ManagedSchemaRegistry.CurrentState expected) {
        Objects.requireNonNull(expected);
        return transactions.read(connection -> {
            ManagedModel model = models.load(connection, expected.databaseId()).orElseThrow(
                ManagedSchemaRegistry.UnknownDatabaseException::new);
            ManagedDatabase database = model.database();
            if (!database.id().equals(expected.databaseId())
                || !database.name().equals(expected.catalogName())
                || database.modelVersion() != expected.modelVersion()
                || database.securityVersion() != expected.securityVersion()
                || database.queryable() != expected.queryable()
                || !Objects.equals(database.currentGenerationId(), expected.generationId())) {
                throw new ManagedSchemaRegistry.AuthorityRegressionException();
            }
            List<ManagedRole> roles = security.load(connection, expected.databaseId());
            CompiledModel compiled = compiler.compile(model, expected.modelVersion(), roles);
            if (!compiled.queryable() || !compiled.databaseId().equals(expected.databaseId())
                || !compiled.catalogName().equals(expected.catalogName())
                || compiled.modelVersion() != expected.modelVersion()) {
                throw new ManagedSchemaRegistry.AuthorityRegressionException();
            }
            return new ManagedGeneration(expected.generationId(), model, roles, compiled, () -> { });
        });
    }
}
