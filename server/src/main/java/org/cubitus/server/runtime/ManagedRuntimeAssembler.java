package org.cubitus.server.runtime;

import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.sql.DataSource;
import mondrian.olap4j.MondrianOlap4jDriver;
import mondrian.xmla.*;
import org.cubitus.server.authorization.*;
import org.cubitus.server.authorization.jdbc.*;
import org.cubitus.server.ddl.AsslCommandDispatcher;
import org.cubitus.server.metadata.*;
import org.cubitus.server.metadata.crypto.*;
import org.cubitus.server.metadata.jdbc.*;
import org.cubitus.server.metadata.source.DataSourceCredential;
import org.cubitus.server.metadata.source.jdbc.JdbcDataSourceRepository;
import org.cubitus.server.model.*;
import org.cubitus.server.model.jdbc.JdbcManagedModelRepository;
import org.cubitus.server.model.relational.jdbc.JdbcDataSourceViewRepository;
import org.cubitus.server.model.security.*;
import org.cubitus.server.model.security.jdbc.JdbcManagedSecurityRepository;
import org.cubitus.server.security.*;
import org.cubitus.server.xmla.ManagedDiscoveryService;

/** Constructs the complete managed-mode runtime from secret references and PostgreSQL authority. */
public final class ManagedRuntimeAssembler {
    public interface Foundation { }

    public interface Components {
        DataSource metadataDataSource(MetadataConfiguration configuration);
        MetadataTransactionManager transactions(DataSource source);
        Foundation foundation(DataSource source, MetadataTransactionManager transactions);
        ManagedRuntime.Lifecycle lifecycle(Foundation foundation);
        ManagedSchemaRegistry registry(Foundation foundation);
        CatalogRoleResolver roles(Foundation foundation);
        default ManagedSessionRegistry sessions(Foundation foundation, ManagedSchemaRegistry registry,
            CatalogRoleResolver roles, ManagedRuntime.Lifecycle lifecycle) {
            return new ManagedSessionRegistry(registry, ignored -> Optional.empty(), lifecycle::currentSecurityVersion, roles);
        }
        XmlaHandler.ConnectionFactory connections(Foundation foundation, ManagedSchemaRegistry registry);
        XmlaHandler.ConnectionFactory secure(XmlaHandler.ConnectionFactory connections,
            CatalogRoleResolver roles, Foundation foundation);
        AsslCommandDispatcher dispatcher(Foundation foundation, ManagedSchemaRegistry registry);
        ManagedCubeAccessPolicy cubePolicy(ManagedSchemaRegistry registry);
        Consumer<XmlaRequest> requestSecurity(Foundation foundation,
            ManagedSchemaRegistry registry, CatalogRoleResolver roles);
        default ManagedDiscoveryService discovery(Foundation foundation) { return null; }
        default Function<String, Optional<ManagedModel>> publicModels(Foundation foundation) { return ignored -> Optional.empty(); }
    }

    private final Components components;

    public ManagedRuntimeAssembler() { this(new ProductionComponents()); }
    public ManagedRuntimeAssembler(Components components) { this.components = Objects.requireNonNull(components); }

    public ManagedRuntime assemble(MetadataConfiguration configuration) {
        Objects.requireNonNull(configuration);
        ManagedRuntime.Lifecycle lifecycle = null;
        ManagedSchemaRegistry registry = null;
        try {
            DataSource source = components.metadataDataSource(configuration);
            MetadataTransactionManager transactions = components.transactions(source);
            Foundation foundation = components.foundation(source, transactions);
            lifecycle = components.lifecycle(foundation);
            registry = components.registry(foundation);
            CatalogRoleResolver roles = components.roles(foundation);
            ManagedSessionRegistry sessions = components.sessions(foundation, registry, roles, lifecycle);
            XmlaHandler.ConnectionFactory connections = components.connections(foundation, registry);
            XmlaHandler.ConnectionFactory secured = components.secure(connections, roles, foundation);
            AsslCommandDispatcher dispatcher = components.dispatcher(foundation, registry);
            ManagedCubeAccessPolicy cubes = components.cubePolicy(registry);
            Consumer<XmlaRequest> requests = components.requestSecurity(foundation, registry, roles);
            return new ManagedRuntime(lifecycle, registry, roles, secured, dispatcher, cubes, requests,
                components.discovery(foundation), components.publicModels(foundation), sessions);
        } catch (RuntimeException | Error failure) {
            close(registry, failure);
            close(lifecycle, failure);
            throw failure;
        }
    }

    private static void close(AutoCloseable value, Throwable failure) {
        if (value == null) return;
        try { value.close(); }
        catch (Exception | Error closeFailure) {
            if (closeFailure != failure) failure.addSuppressed(closeFailure);
        }
    }

    private record ProductionFoundation(DataSource source, MetadataTransactionManager transactions,
        MetadataMigrationRunner migrations, BootstrapAdministratorService bootstrap,
        JdbcManagedDatabaseRepository databases, JdbcDataSourceRepository sources,
        JdbcManagedModelRepository models, JdbcManagedSecurityRepository security,
        JdbcManagedRuntimeStore runtimeStore, JdbcMetadataMutationRepository mutations,
        ModelValidator validator, CredentialCipher cipher,
        OperationalAuthorizationService authorization, ServerAdministrationService serverAdministration,
        JdbcServerAdministratorRepository administrators,
        AsslSecurityMapper securityMapper) implements Foundation { }

    private static final class ProductionComponents implements Components {
        private ProductionFoundation current;
        private ManagedSessionRegistry sessions;
        @Override public DataSource metadataDataSource(MetadataConfiguration configuration) {
            return new DriverManagerDataSource(configuration);
        }

        @Override public MetadataTransactionManager transactions(DataSource source) {
            return MetadataTransactionManager.jdbc(source);
        }

        @Override public Foundation foundation(DataSource source, MetadataTransactionManager transactions) {
            OidcConfiguration oidc = OidcConfiguration.runtime();
            String issuer = oidc.issuer().toString();
            CredentialCipher cipher = new AesGcmCredentialCipher(FileMasterKeyProvider.runtime());
            JdbcManagedDatabaseRepository databases = new JdbcManagedDatabaseRepository();
            JdbcDataSourceRepository sources = new JdbcDataSourceRepository(cipher);
            JdbcDataSourceViewRepository views = new JdbcDataSourceViewRepository();
            JdbcManagedModelRepository models = new JdbcManagedModelRepository(sources, views);
            JdbcManagedSecurityRepository security = new JdbcManagedSecurityRepository();
            MondrianModelCompiler compiler = new MondrianModelCompiler();
            MondrianSecurityCompiler securityCompiler = new MondrianSecurityCompiler(issuer);
            JdbcManagedRuntimeStore.ModelCompiler managedCompiler = (model, version, roles) ->
                compiler.compile(model, version, roles, securityCompiler);
            JdbcManagedRuntimeStore runtimeStore = new JdbcManagedRuntimeStore(
                transactions, databases, models, security, managedCompiler);
            ModelValidator validator = new ModelValidator(managedCompiler::compile);
            JdbcMetadataMutationRepository mutations = new JdbcMetadataMutationRepository(
                databases, sources, views, models, security);
            JdbcServerAdministratorRepository administrators = new JdbcServerAdministratorRepository(transactions);
            JdbcOperationalPermissionRepository permissions = new JdbcOperationalPermissionRepository(transactions);
            OperationalAuthorizationService authorization =
                new OperationalAuthorizationService(administrators, permissions);
            ServerAdministrationService serverAdministration =
                new ServerAdministrationService(authorization, permissions);
            BootstrapAdministratorService bootstrap = new BootstrapAdministratorService(administrators,
                () -> BootstrapConfiguration.from(System.getenv()), () -> keycloak(oidc));
            ProductionFoundation foundation = new ProductionFoundation(source, transactions, new MetadataMigrationRunner(), bootstrap,
                databases, sources, models, security, runtimeStore, mutations, validator, cipher,
                authorization, serverAdministration, administrators, new AsslSecurityMapper(issuer));
            if (current != null) throw new IllegalStateException("Managed runtime assembler is single-use");
            current = foundation;
            return foundation;
        }

        @Override public ManagedRuntime.Lifecycle lifecycle(Foundation foundation) {
            ProductionFoundation managed = production(foundation);
            return new ManagedRuntime.Lifecycle() {
                private final AtomicBoolean closed = new AtomicBoolean();
                @Override public void migrate() { open(); managed.migrations().migrate(managed.source()); }
                @Override public void bootstrap() { open(); managed.bootstrap().ensureBootstrapAdministrator(); }
                @Override public List<UUID> databaseIds() { open(); return managed.runtimeStore().databaseIds(); }
                @Override public long currentSecurityVersion(UUID databaseId) {
                    open(); return managed.runtimeStore().currentSecurityVersion(databaseId);
                }
                @Override public void close() { closed.set(true); }
                private void open() { if (closed.get()) throw new IllegalStateException("Managed runtime is closed"); }
            };
        }

        @Override public ManagedSchemaRegistry registry(Foundation foundation) {
            return new ManagedSchemaRegistry(production(foundation).runtimeStore());
        }

        @Override public CatalogRoleResolver roles(Foundation foundation) {
            ProductionFoundation managed = production(foundation);
            return new CatalogRoleResolver(managed.security().authorizationSource(managed.transactions()));
        }

        @Override public ManagedSessionRegistry sessions(Foundation foundation, ManagedSchemaRegistry registry,
            CatalogRoleResolver roles, ManagedRuntime.Lifecycle lifecycle) {
            ProductionFoundation managed = production(foundation);
            sessions = new ManagedSessionRegistry(registry, managed.runtimeStore()::resolveCatalog,
                lifecycle::currentSecurityVersion, roles);
            return sessions;
        }

        @Override public XmlaHandler.ConnectionFactory connections(Foundation foundation,
            ManagedSchemaRegistry registry) {
            ProductionFoundation managed = production(foundation);
            return new ManagedConnectionFactory(registry,
                (dataSourceInfo, catalog) -> managed.runtimeStore().resolveCatalog(catalog),
                (databaseId, dataSourceId) -> managed.transactions().read(connection ->
                    managed.sources().findCredential(connection, databaseId, dataSourceId)
                        .orElseThrow(() -> new IllegalStateException("Managed DataSource credential is unavailable"))),
                managed.cipher(), new MondrianManagedConnectionOpener(new MondrianOlap4jDriver()), sessions);
        }

        @Override public XmlaHandler.ConnectionFactory secure(XmlaHandler.ConnectionFactory connections,
            CatalogRoleResolver roles, Foundation foundation) {
            return new SecuredConnectionFactory(connections, roles, (dataSourceInfo, catalog) -> {
                ManagedGeneration generation = sessions.select(catalog);
                return new SecuredConnectionFactory.ManagedCatalog(generation.databaseId(), generation.securityVersion());
            });
        }

        @Override public AsslCommandDispatcher dispatcher(Foundation foundation, ManagedSchemaRegistry registry) {
            ProductionFoundation managed = production(foundation);
            MetadataMutationService service = new MetadataMutationService(managed.transactions(),
                managed.mutations(), managed.validator(), registry::publish, UUID::randomUUID, Clock.systemUTC());
            ManagedAsslMutationPreparer preparer = new ManagedAsslMutationPreparer(
                asslId -> managed.transactions().read(connection -> managed.databases().findByAsslId(connection, asslId)),
                managed.cipher(), UUID::randomUUID, UUID::randomUUID, managed.securityMapper());
            AsslCommandDispatcher.MutationService database =
                new AsslMetadataMutationAdapter(service::execute, preparer);
            ManagedAsslMutationRouter routed = new ManagedAsslMutationRouter(
                database, managed.serverAdministration());
            return new AsslCommandDispatcher(managed.authorization(), routed,
                managed.securityMapper().mappers());
        }

        @Override public ManagedCubeAccessPolicy cubePolicy(ManagedSchemaRegistry registry) {
            return ManagedCubeAccessPolicy.managed(catalog ->
                Optional.of(sessions.select(catalog).compiledModel()));
        }

        @Override public Consumer<XmlaRequest> requestSecurity(Foundation foundation,
            ManagedSchemaRegistry registry, CatalogRoleResolver roles) {
            return request -> requestedCatalog(request).ifPresent(sessions::select);
        }

        @Override public ManagedDiscoveryService discovery(Foundation foundation) {
            ProductionFoundation managed = production(foundation);
            return new ManagedDiscoveryService(managed.authorization(), asslId -> managed.transactions().read(connection -> {
                var database = managed.databases().findByAsslId(connection, asslId);
                if (database.isEmpty()) return Optional.empty();
                UUID id = database.get().id();
                var model = managed.models().load(connection, id).orElseThrow();
                return Optional.of(new ManagedDiscoveryService.Snapshot(model, managed.security().load(connection, id)));
            }), managed.administrators()::list);
        }
        @Override public Function<String, Optional<ManagedModel>> publicModels(Foundation foundation) {
            ProductionFoundation managed = production(foundation);
            return catalog -> managed.transactions().read(connection -> {
                var database = managed.databases().findByName(connection, catalog);
                return database.isEmpty() ? Optional.empty() : managed.models().load(connection, database.get().id());
            });
        }

        private static HttpKeycloakAdminClient keycloak(OidcConfiguration oidc) {
            Map<String, String> environment = System.getenv();
            return new HttpKeycloakAdminClient(URI.create(required(environment, "CUBITUS_KEYCLOAK_BASE_URI")),
                required(environment, "CUBITUS_KEYCLOAK_REALM"), oidc.issuer().toString(),
                required(environment, "CUBITUS_KEYCLOAK_ADMIN_USERNAME"),
                Path.of(required(environment, "CUBITUS_KEYCLOAK_ADMIN_PASSWORD_FILE")), Duration.ofSeconds(5));
        }

        private static String required(Map<String, String> environment, String key) {
            String value = environment.get(key);
            if (value == null || value.isBlank()) throw new IllegalArgumentException("Managed runtime configuration is incomplete");
            return value.trim();
        }

        private static Optional<String> requestedCatalog(XmlaRequest request) {
            String property = request.getProperties().get("Catalog");
            if (property != null && !property.isBlank()) return Optional.of(property);
            Object restriction = request.getRestrictions().get("CATALOG_NAME");
            if (restriction instanceof List<?> values && values.size() == 1
                && values.get(0) instanceof String catalog && !catalog.isBlank()) return Optional.of(catalog);
            return Optional.empty();
        }

        private static ProductionFoundation production(Foundation foundation) {
            if (!(foundation instanceof ProductionFoundation managed))
                throw new IllegalArgumentException("Managed production foundation is required");
            return managed;
        }
    }
}
