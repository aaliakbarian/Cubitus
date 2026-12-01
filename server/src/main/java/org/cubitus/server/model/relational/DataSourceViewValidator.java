package org.cubitus.server.model.relational;

import java.util.*;
import org.cubitus.server.metadata.source.DataSourceDefinitionMapper;
import org.cubitus.server.metadata.source.ManagedDataSource;

/** Pure local validation. Errors identify public managed objects, never SQL or generated runtime names. */
public final class DataSourceViewValidator {
    @FunctionalInterface public interface DataSourceLookup { List<ManagedDataSource> list(UUID databaseId); }
    public record ValidationError(String objectId, String code) { }
    public record ValidationResult(List<ValidationError> errors) {
        public ValidationResult { errors = List.copyOf(errors); }
        public boolean valid() { return errors.isEmpty(); }
        public void requireValid() {
            if (!valid()) throw new IllegalArgumentException("Invalid DataSourceView references or unsupported relational mapping");
        }
    }

    public ValidationResult validate(ManagedDataSourceView view, DataSourceLookup lookup) {
        List<ValidationError> errors = new ArrayList<>(validateStructure(view).errors());
        try {
            DataSourceDefinitionMapper.validateBindings(view.databaseId(), lookup.list(view.databaseId()), Set.of(view.dataSourceId()), false);
        } catch (IllegalArgumentException invalid) {
            errors.add(new ValidationError(view.asslId(), "INVALID_DATASOURCE_BINDING"));
        }
        return new ValidationResult(errors);
    }

    public ValidationResult validateStructure(ManagedDataSourceView view) {
        Map<UUID, ManagedRelation> relations = new HashMap<>();
        Set<UUID> ids = new HashSet<>(); ids.add(view.id());
        Set<String> aliases = new HashSet<>(), names = new HashSet<>();
        List<ValidationError> errors = new ArrayList<>();
        for (ManagedRelation relation : view.relations()) {
            if (!ids.add(relation.id()) || relations.put(relation.id(), relation) != null || !names.add(relation.asslId()))
                errors.add(new ValidationError(relation.asslId(), "DUPLICATE_RELATION"));
            if (!aliases.add(relation.alias())) errors.add(new ValidationError(relation.asslId(), "DUPLICATE_ALIAS"));
            if (!view.dataSourceId().equals(relation.dataSourceId())) errors.add(new ValidationError(relation.asslId(), "CROSS_SOURCE_RELATION"));
        }
        names.clear(); Set<UUID> keyed = new HashSet<>();
        for (LogicalPrimaryKey key : view.primaryKeys()) {
            if (!ids.add(key.id()) || !names.add(key.asslId()) || !keyed.add(key.relationId()))
                errors.add(new ValidationError(key.asslId(), "DUPLICATE_KEY"));
            if (!column(relations, key.relationId(), key.column())) errors.add(new ValidationError(key.asslId(), "UNRESOLVED_KEY"));
        }
        names.clear(); Map<UUID, UUID> components = new HashMap<>();
        relations.keySet().forEach(id -> components.put(id, id));
        for (InnerRelationship join : view.relationships()) {
            if (!ids.add(join.id()) || !names.add(join.asslId())) errors.add(new ValidationError(join.asslId(), "DUPLICATE_RELATIONSHIP"));
            if (!column(relations, join.leftRelationId(), join.leftColumn()) || !column(relations, join.rightRelationId(), join.rightColumn())) {
                errors.add(new ValidationError(join.asslId(), "UNRESOLVED_RELATIONSHIP"));
                continue;
            }
            UUID left = component(components, join.leftRelationId()), right = component(components, join.rightRelationId());
            if (left.equals(right)) errors.add(new ValidationError(join.asslId(), "NON_TREE_RELATIONSHIP"));
            else components.put(left, right);
        }
        names.clear();
        for (ColumnBinding binding : view.bindings()) {
            if (!ids.add(binding.id()) || !names.add(binding.objectId() + ":" + binding.usage().name()))
                errors.add(new ValidationError(binding.objectId(), "DUPLICATE_BINDING"));
            if (!relations.containsKey(binding.relationId()) || (binding.usage() != ColumnBinding.Usage.FACT
                && !column(relations, binding.relationId(), binding.column())))
                errors.add(new ValidationError(binding.objectId(), "UNRESOLVED_BINDING"));
        }
        return new ValidationResult(errors);
    }
    private static UUID component(Map<UUID, UUID> components, UUID id) {
        UUID root = id;
        while (!components.get(root).equals(root)) root = components.get(root);
        while (!id.equals(root)) { UUID next = components.get(id); components.put(id, root); id = next; }
        return root;
    }
    private static boolean column(Map<UUID, ManagedRelation> relations, UUID id, String column) {
        return relations.containsKey(id) && relations.get(id).columns().contains(column);
    }
}
