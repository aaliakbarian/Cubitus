package org.cubitus.server.security;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public class OidcConfigurationTest {
    static Map<String, String> environment() {
        return new HashMap<>(Map.of("CUBITUS_OIDC_ISSUER", "http://localhost:18081/realms/cubitus",
            "CUBITUS_OIDC_AUDIENCE", "cubitus", "CUBITUS_OIDC_JWS_ALGORITHMS", "RS256"));
    }

    @Test public void propertyValuesOverrideEnvironment() {
        Map<String, String> properties = Map.of("cubitus.oidc.issuer", " https://issuer.example/realm ",
            "cubitus.oidc.audience", " warehouse ", "cubitus.oidc.jwsAlgorithms", " RS256, ES256 ",
            "cubitus.oidc.jwksUri", " https://keys.example/certs ");
        OidcConfiguration config = OidcConfiguration.load(properties::get, environment()::get);
        assertEquals(URI.create("https://issuer.example/realm"), config.issuer());
        assertEquals("warehouse", config.audience());
        assertEquals(Set.of("RS256", "ES256"), config.jwsAlgorithms());
        assertEquals(URI.create("https://keys.example/certs"), config.jwksUri());
        assertThrows(UnsupportedOperationException.class, () -> config.jwsAlgorithms().add("HS256"));
    }

    @Test public void blankOrMalformedRequiredValuesFailInitialization() {
        for (String key : environment().keySet()) {
            Map<String, String> env = environment();
            env.remove(key);
            assertThrows(IllegalArgumentException.class, () -> OidcConfiguration.load(k -> null, env::get));
            env.put(key, "  ");
            assertThrows(IllegalArgumentException.class, () -> OidcConfiguration.load(k -> null, env::get));
        }
        for (String issuer : new String[] {"relative", "ftp://example.org", "https://", "http://host/#fragment", "http://user:pass@host/", "http://host/?query=x"}) {
            Map<String, String> env = environment();
            env.put("CUBITUS_OIDC_ISSUER", issuer);
            assertThrows(IllegalArgumentException.class, () -> OidcConfiguration.load(k -> null, env::get));
        }
        assertThrows(IllegalArgumentException.class, () -> OidcConfiguration.load(
            k -> k.equals("cubitus.oidc.audience") ? " " : null, environment()::get));
    }

    @Test public void algorithmsRejectNoneAndSymmetricValues() {
        for (String algorithm : new String[] {"none", "HS256", "HS384", "HS512", "RS256,HS256", "RS256,", "invented"}) {
            Map<String, String> env = environment();
            env.put("CUBITUS_OIDC_JWS_ALGORITHMS", algorithm);
            assertThrows(IllegalArgumentException.class, () -> OidcConfiguration.load(k -> null, env::get));
        }
    }

    @Test public void optionalJwksUriDoesNotChangeIssuer() {
        Map<String, String> env = environment();
        OidcConfiguration discovered = OidcConfiguration.load(k -> null, env::get);
        assertNull(discovered.jwksUri());
        env.put("CUBITUS_OIDC_JWKS_URI", "http://keycloak:8080/certs");
        OidcConfiguration overridden = OidcConfiguration.load(k -> null, env::get);
        assertEquals(discovered.issuer(), overridden.issuer());
        assertEquals(URI.create("http://keycloak:8080/certs"), overridden.jwksUri());
        env.put("CUBITUS_OIDC_JWKS_URI", " ");
        assertThrows(IllegalArgumentException.class, () -> OidcConfiguration.load(k -> null, env::get));
        env.put("CUBITUS_OIDC_JWKS_URI", "file:///tmp/keys");
        assertThrows(IllegalArgumentException.class, () -> OidcConfiguration.load(k -> null, env::get));
    }
}
