package org.cubitus.server.metadata.source;

import java.util.*;
import org.cubitus.server.ddl.AsslElement;
import org.cubitus.server.metadata.crypto.*;
import org.cubitus.server.metadata.crypto.CredentialCipher.CredentialIdentity;

/** Local ASSL mapping only. No JDBC driver loading, connections, or connection tester.
 * Supported ConnectionString keys: JdbcUrl (or Data Source), JdbcDriver (or Provider),
 * User ID, Password, and the public property allowlist. ImpersonationInfo may instead supply
 * Account and Password using ImpersonateAccount. SQL/OLE DB connection strings are unsupported.
 */
public final class DataSourceDefinitionMapper {
    private static final String NS = "http://schemas.microsoft.com/analysisservices/2003/engine";
    private final CredentialCipher cipher;
    public DataSourceDefinitionMapper(CredentialCipher cipher) { this.cipher = Objects.requireNonNull(cipher); }

    public record MappedDefinition(ManagedDataSource source, DataSourceCredential credential) {
        @Override public String toString() { return "MappedDataSource[source=" + source + ", credential=redacted]"; }
    }

    public MappedDefinition map(UUID databaseId, UUID sourceId, AsslElement definition, long version, boolean executable) {
        Map<String, String> fields = fields(definition, "DataSource", Set.of("ID", "Name", "Description", "ConnectionString",
            "ImpersonationInfo", "Timeout"));
        String asslId = required(fields.get("ID")), name = required(fields.get("Name"));
        Map<String, String> connection = new HashMap<>();
        for (String entry : required(fields.get("ConnectionString")).split(";", -1)) {
            int equals = entry.indexOf('=');
            if (equals < 1) throw invalid();
            String key = entry.substring(0, equals).trim(), value = entry.substring(equals + 1);
            if (connection.putIfAbsent(key, value) != null) throw invalid();
        }
        String url = takeAlias(connection, "JdbcUrl", "Data Source");
        String driver = takeAlias(connection, "JdbcDriver", "Provider");
        String user = connection.remove("User ID"), password = connection.remove("Password");
        for (AsslElement child : definition.children()) {
            if (child.name().getLocalPart().equals("ImpersonationInfo")) {
                Map<String, String> impersonation = fields(child, "ImpersonationInfo", Set.of("ImpersonationMode", "Account", "Password"));
                if (!"ImpersonateAccount".equals(impersonation.get("ImpersonationMode"))
                    || user != null || password != null) throw invalid();
                user = required(impersonation.get("Account"));
                password = required(impersonation.get("Password"));
            }
        }
        if (user != null && connection.putIfAbsent("user", user) != null) throw invalid();
        char[] plaintext = required(password).toCharArray();
        try {
            ManagedDataSource source = new ManagedDataSource(sourceId, databaseId, asslId, name, url, driver, connection, version, executable);
            EncryptedCredential encrypted = cipher.encrypt(plaintext, new CredentialIdentity(databaseId, sourceId, "PASSWORD", 1));
            return new MappedDefinition(source, new DataSourceCredential(databaseId, sourceId, "PASSWORD", encrypted));
        } finally {
            Arrays.fill(plaintext, '\0');
            connection.clear();
        }
    }

    public void validateCredential(ManagedDataSource source, DataSourceCredential credential) {
        if (credential == null || !source.id().equals(credential.dataSourceId())
            || !source.databaseId().equals(credential.databaseId())) throw invalid();
        char[] plaintext = cipher.decrypt(credential.encrypted(),
            new CredentialIdentity(source.databaseId(), source.id(), credential.credentialType(), credential.encrypted().formatVersion()));
        Arrays.fill(plaintext, '\0');
    }

    public static void validateBindings(UUID databaseId, List<ManagedDataSource> sources, Set<UUID> bindings, boolean queryable) {
        Objects.requireNonNull(databaseId);
        Objects.requireNonNull(bindings);
        Map<UUID, ManagedDataSource> byId = new HashMap<>();
        Set<String> asslIds = new HashSet<>(), names = new HashSet<>();
        UUID executable = null;
        for (ManagedDataSource source : sources) {
            if (!databaseId.equals(source.databaseId()) || byId.put(source.id(), source) != null
                || !asslIds.add(source.asslId()) || !names.add(source.name())) throw invalid();
            if (source.executable()) {
                if (executable != null) throw invalid();
                executable = source.id();
            }
        }
        if ((queryable && executable == null) || bindings.size() > 1 || !byId.keySet().containsAll(bindings)
            || (executable != null && bindings.stream().anyMatch(id -> !byId.get(id).executable()))) throw invalid();
    }

    private static Map<String, String> fields(AsslElement element, String expected, Set<String> allowed) {
        if (!NS.equals(element.name().getNamespaceURI()) || !expected.equals(element.name().getLocalPart())
            || !element.text().isBlank()) throw invalid();
        Map<String, String> result = new HashMap<>();
        for (AsslElement child : element.children()) {
            String name = child.name().getLocalPart();
            if (!NS.equals(child.name().getNamespaceURI()) || !allowed.contains(name)
                || result.putIfAbsent(name, child.text()) != null
                || (!name.equals("ImpersonationInfo") && !child.children().isEmpty())) throw invalid();
        }
        return result;
    }
    private static String takeAlias(Map<String, String> values, String first, String second) {
        String value = values.remove(first), alternative = values.remove(second);
        if (value != null && alternative != null) throw invalid();
        return required(value == null ? alternative : value);
    }
    private static String required(String value) { if (value == null || value.isBlank()) throw invalid(); return value; }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid DataSource definition or binding"); }
}
