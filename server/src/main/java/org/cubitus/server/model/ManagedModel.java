package org.cubitus.server.model;

import java.util.*;
import java.util.function.Function;
import org.cubitus.server.metadata.ManagedDatabase;
import org.cubitus.server.metadata.source.ManagedDataSource;
import org.cubitus.server.model.relational.ManagedDataSourceView;

/** Immutable metadata snapshot; credentials are owned separately by the source repository. */
public record ManagedModel(ManagedDatabase database, List<ManagedDataSource> sources,
    List<ManagedDataSourceView> dataSourceViews, List<ManagedDimension> dimensions, List<ManagedCube> cubes) {
    public ManagedModel {
        Objects.requireNonNull(database);
        sources = ordered(sources, ManagedDataSource::asslId);
        dataSourceViews = ordered(dataSourceViews, ManagedDataSourceView::asslId);
        dimensions = ordered(dimensions, ManagedDimension::asslId);
        cubes = ordered(cubes, ManagedCube::asslId);
    }
    static <T> List<T> ordered(List<T> values, Function<T, String> key) {
        return values.stream().sorted(Comparator.comparing(key)).toList();
    }
    static void identity(UUID id, UUID parent, String asslId, String name) {
        Objects.requireNonNull(id); Objects.requireNonNull(parent); text(asslId); text(name);
    }
    static String text(String value) {
        if (value == null || value.isBlank() || value.length() > 256
            || value.chars().anyMatch(Character::isISOControl)) throw invalid();
        return value;
    }
    static void version(long version) { if (version < 0) throw invalid(); }
    static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid managed multidimensional model or unsupported mapping"); }
}
