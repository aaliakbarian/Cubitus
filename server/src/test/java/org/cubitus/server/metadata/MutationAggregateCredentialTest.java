package org.cubitus.server.metadata;

import java.util.*;
import org.cubitus.server.metadata.crypto.EncryptedCredential;
import org.cubitus.server.metadata.source.DataSourceCredential;
import org.junit.Test;
import static org.junit.Assert.*;

public class MutationAggregateCredentialTest {
    private static final UUID DB = ModelValidatorTest.DB, SOURCE = new UUID(0, 9551);

    @Test public void aggregateCarriesOnlyEncryptedCredentialWritesWithExactIdentity() {
        DataSourceCredential credential = credential(DB, SOURCE);
        MutationRequest.Aggregate aggregate = new MutationRequest.Aggregate(
            ModelValidatorTest.model(0, 0, 0, "Sales"), List.of(), Map.of(SOURCE, credential));
        assertSame(credential, aggregate.credentials().get(SOURCE));
        assertFalse(aggregate.toString().contains("plaintext"));
        assertThrows(IllegalArgumentException.class, () -> new MutationRequest.Aggregate(
            ModelValidatorTest.model(0, 0, 0, "Sales"), List.of(),
            Map.of(new UUID(0, 9552), credential)));
        assertThrows(IllegalArgumentException.class, () -> new MutationRequest.Aggregate(
            ModelValidatorTest.model(0, 0, 0, "Sales"), List.of(),
            Map.of(SOURCE, credential(new UUID(0, 9553), SOURCE))));
    }

    private static DataSourceCredential credential(UUID database, UUID source) {
        return new DataSourceCredential(database, source, "PASSWORD",
            new EncryptedCredential("AES/GCM/NoPadding", 1, 1,
                new byte[] {1, 2, 3}, new byte[12], new byte[16]));
    }
}
