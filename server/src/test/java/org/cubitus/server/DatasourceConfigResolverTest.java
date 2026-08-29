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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class DatasourceConfigResolverTest {
    @Test
    public void systemPropertyWinsOverEnvironment() {
        Path propertyPath = Paths.get("/property/datasources.xml");
        DatasourceConfigResolver resolver = resolver(
            " /property/datasources.xml ",
            "/environment/datasources.xml",
            path -> true);

        DatasourceConfigResolver.Resolution result = resolver.resolve();

        assertEquals(propertyPath, result.path());
        assertEquals(DatasourceConfigResolver.Source.SYSTEM_PROPERTY, result.source());
        assertTrue(result.available());
    }

    @Test
    public void blankPropertyFallsBackToEnvironment() {
        DatasourceConfigResolver.Resolution result = resolver(
            "  ", "/environment/datasources.xml", path -> true).resolve();

        assertEquals(Paths.get("/environment/datasources.xml"), result.path());
        assertEquals(DatasourceConfigResolver.Source.ENVIRONMENT, result.source());
    }

    @Test
    public void blankOverridesFallBackToDefault() {
        DatasourceConfigResolver.Resolution result = resolver(
            null, "\t", path -> true).resolve();

        assertEquals(Paths.get("/opt/cubitus/config/datasources.xml"), result.path());
        assertEquals(DatasourceConfigResolver.Source.DEFAULT, result.source());
    }

    @Test
    public void inaccessibleSelectionIsUnavailable() {
        DatasourceConfigResolver.Resolution result = resolver(
            "/missing/datasources.xml", null, path -> false).resolve();

        assertFalse(result.available());
    }

    @Test
    public void availablePathProducesNormalizedFileUri() {
        Path relative = Paths.get("config", "..", "config", "datasources.xml");
        DatasourceConfigResolver.Resolution result = new DatasourceConfigResolver(
            () -> relative.toString(), () -> null,
            Paths.get("/opt/cubitus/config/datasources.xml"), path -> true).resolve();

        assertEquals(relative.toAbsolutePath().normalize().toUri().toString(), result.uri());
    }

    @Test
    public void productionPredicateAcceptsReadableRegularFile() throws IOException {
        Path file = Files.createTempFile("datasources", ".xml");
        try {
            DatasourceConfigResolver.Resolution result = new DatasourceConfigResolver(
                () -> file.toString(), () -> null,
                DatasourceConfigResolver.DEFAULT_PATH,
                DatasourceConfigResolver::isReadableRegularFile).resolve();

            assertTrue(result.available());
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    public void productionPredicateRejectsDirectory() throws IOException {
        Path directory = Files.createTempDirectory("datasources");
        try {
            DatasourceConfigResolver.Resolution result = new DatasourceConfigResolver(
                () -> directory.toString(), () -> null,
                DatasourceConfigResolver.DEFAULT_PATH,
                DatasourceConfigResolver::isReadableRegularFile).resolve();

            assertFalse(result.available());
        } finally {
            Files.deleteIfExists(directory);
        }
    }

    @Test
    public void productionPredicateRejectsMissingPath() throws IOException {
        Path directory = Files.createTempDirectory("datasources");
        Path missing = directory.resolve("datasources.xml");
        try {
            DatasourceConfigResolver.Resolution result = new DatasourceConfigResolver(
                () -> missing.toString(), () -> null,
                DatasourceConfigResolver.DEFAULT_PATH,
                DatasourceConfigResolver::isReadableRegularFile).resolve();

            assertFalse(result.available());
        } finally {
            Files.deleteIfExists(directory);
        }
    }

    @Test
    public void selectedPathIsCheckedOnce() {
        AtomicInteger checks = new AtomicInteger();
        DatasourceConfigResolver.Resolution result = resolver(
            "/property/datasources.xml", "/environment/datasources.xml", path -> {
                checks.incrementAndGet();
                return true;
            }).resolve();

        assertEquals(1, checks.get());
        assertEquals(Paths.get("/property/datasources.xml"), result.path());
    }

    @Test
    public void unavailablePathCannotProduceUri() {
        DatasourceConfigResolver.Resolution result = resolver(
            "/missing/datasources.xml", null, path -> false).resolve();

        IllegalStateException exception = assertThrows(
            IllegalStateException.class, result::uri);
        assertEquals("Datasource configuration is unavailable", exception.getMessage());
    }

    private static DatasourceConfigResolver resolver(
        String property,
        String environment,
        java.util.function.Predicate<Path> readableRegularFile) {
        return new DatasourceConfigResolver(
            () -> property,
            () -> environment,
            Paths.get("/opt/cubitus/config/datasources.xml"),
            readableRegularFile);
    }
}
