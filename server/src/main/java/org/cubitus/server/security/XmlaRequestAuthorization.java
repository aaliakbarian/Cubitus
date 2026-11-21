package org.cubitus.server.security;

import java.util.List;
import java.util.Objects;
import mondrian.xmla.RowsetDefinition;
import mondrian.xmla.XmlaException;
import mondrian.xmla.XmlaHandler;
import mondrian.xmla.XmlaRequest;
import org.olap4j.metadata.XmlaConstants.Method;
import static mondrian.xmla.XmlaConstants.*;

/** Explicit policy for the rowsets that can bypass the connection authorization boundary. */
public final class XmlaRequestAuthorization {
    public enum Level { PROVIDER_LEVEL, CATALOG_PREFLIGHT, CONNECTION_BACKED }

    public record Requirement(Level level, String catalog) { }

    private final XmlaHandler.ConnectionFactory factory;

    public XmlaRequestAuthorization(XmlaHandler.ConnectionFactory factory) {
        this.factory = Objects.requireNonNull(factory);
    }

    public Requirement classify(XmlaRequest request) {
        if (request.getMethod() != Method.DISCOVER) {
            return new Requirement(Level.CONNECTION_BACKED, null);
        }
        RowsetDefinition rowset;
        try {
            rowset = RowsetDefinition.valueOf(request.getRequestType());
        } catch (IllegalArgumentException e) {
            // Let the inherited parser/handler report unknown request types.
            return new Requirement(Level.CONNECTION_BACKED, null);
        }
        Level level = classifyRowset(rowset);
        if (rowset == RowsetDefinition.DISCOVER_DATASOURCES
            && factory.getPreConfiguredDiscoverDatasourcesResponse() != null) {
            throw new AccessDeniedException("Preconfigured datasource discovery is not authorized");
        }
        if (level != Level.CATALOG_PREFLIGHT) {
            return new Requirement(level, null);
        }
        Object restriction = request.getRestrictions().get("CATALOG_NAME");
        if (!(restriction instanceof List<?> values) || values.size() != 1
            || !(values.get(0) instanceof String catalog) || catalog.isBlank()
            || (request.getProperties().containsKey("Catalog")
                && !catalog.equals(request.getProperties().get("Catalog")))) {
            throw new XmlaException(CLIENT_FAULT_FC, HSB_BAD_RESTRICTIONS_CODE,
                HSB_BAD_RESTRICTIONS_FAULT_FS,
                new IllegalArgumentException("MDSCHEMA_PROPERTIES requires one nonblank CATALOG_NAME"
                    + " and an absent or identical Catalog property"));
        }
        return new Requirement(level, catalog);
    }

    static Level classifyRowset(RowsetDefinition rowset) {
        if (rowset == null) {
            throw new AccessDeniedException("Unclassified XMLA rowset");
        }
        // Deliberately explicit: new enum constants must fail closed until reviewed.
        return switch (rowset) {
        case DISCOVER_PROPERTIES, DBSCHEMA_PROVIDER_TYPES -> Level.PROVIDER_LEVEL;
        case MDSCHEMA_PROPERTIES -> Level.CATALOG_PREFLIGHT;
        case DISCOVER_DATASOURCES -> Level.CONNECTION_BACKED; // conditional check above
        case DISCOVER_SCHEMA_ROWSETS, DISCOVER_ENUMERATORS, DISCOVER_KEYWORDS, DISCOVER_LITERALS,
            DBSCHEMA_CATALOGS, DBSCHEMA_COLUMNS, DBSCHEMA_SCHEMATA, DBSCHEMA_TABLES,
            DBSCHEMA_TABLES_INFO, MDSCHEMA_ACTIONS, MDSCHEMA_CUBES, MDSCHEMA_DIMENSIONS,
            MDSCHEMA_FUNCTIONS, MDSCHEMA_HIERARCHIES, MDSCHEMA_LEVELS, MDSCHEMA_MEASURES,
            MDSCHEMA_MEMBERS, MDSCHEMA_SETS, MDSCHEMA_KPIS, MDSCHEMA_MEASUREGROUPS,
            DISCOVER_XML_METADATA, DBSCHEMA_SOURCE_TABLES, MDSCHEMA_MEASUREGROUP_DIMENSIONS
            -> Level.CONNECTION_BACKED;
        default -> throw new AccessDeniedException("Unclassified XMLA rowset");
        };
    }
}
