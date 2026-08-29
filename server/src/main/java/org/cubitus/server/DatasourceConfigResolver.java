/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2024 - 2026 by Pentaho Canada Inc. : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2030-06-15
 ******************************************************************************/

package org.cubitus.server;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.function.Predicate;
import java.util.function.Supplier;

final class DatasourceConfigResolver {
    static final String SYSTEM_PROPERTY = "cubitus.datasources";
    static final String ENVIRONMENT_VARIABLE = "CUBITUS_DATASOURCES";
    static final Path DEFAULT_PATH =
        Paths.get("/opt/cubitus/config/datasources.xml");

    private final Supplier<String> propertySupplier;
    private final Supplier<String> environmentSupplier;
    private final Path defaultPath;
    private final Predicate<Path> readableRegularFile;

    DatasourceConfigResolver(
        Supplier<String> propertySupplier,
        Supplier<String> environmentSupplier,
        Path defaultPath,
        Predicate<Path> readableRegularFile) {
        this.propertySupplier = propertySupplier;
        this.environmentSupplier = environmentSupplier;
        this.defaultPath = defaultPath;
        this.readableRegularFile = readableRegularFile;
    }

    static DatasourceConfigResolver runtime() {
        return new DatasourceConfigResolver(
            () -> System.getProperty(SYSTEM_PROPERTY),
            () -> System.getenv(ENVIRONMENT_VARIABLE),
            DEFAULT_PATH,
            DatasourceConfigResolver::isReadableRegularFile);
    }

    Resolution resolve() {
        String property = candidate(propertySupplier.get());
        if (property != null) {
            Path path = Paths.get(property);
            return new Resolution(
                path, Source.SYSTEM_PROPERTY, readableRegularFile.test(path));
        }

        String environment = candidate(environmentSupplier.get());
        if (environment != null) {
            Path path = Paths.get(environment);
            return new Resolution(
                path, Source.ENVIRONMENT, readableRegularFile.test(path));
        }

        return new Resolution(
            defaultPath, Source.DEFAULT, readableRegularFile.test(defaultPath));
    }

    static boolean isReadableRegularFile(Path path) {
        return Files.isRegularFile(path) && Files.isReadable(path);
    }

    private static String candidate(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    enum Source {
        SYSTEM_PROPERTY,
        ENVIRONMENT,
        DEFAULT
    }

    record Resolution(Path path, Source source, boolean available) {
        String uri() {
            if (!available) {
                throw new IllegalStateException(
                    "Datasource configuration is unavailable");
            }
            return path.toAbsolutePath().normalize().toUri().toString();
        }
    }
}
