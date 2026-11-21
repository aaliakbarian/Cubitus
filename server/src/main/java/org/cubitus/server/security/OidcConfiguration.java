package org.cubitus.server.security;

import java.net.URI;
import java.util.Arrays;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.factories.DefaultJWSVerifierFactory;

/** Validated configuration only; construction never contacts the issuer. */
public record OidcConfiguration(URI issuer, String audience, Set<String> jwsAlgorithms, URI jwksUri) {
    public static final int CONNECT_TIMEOUT_MILLIS = 2_000;
    public static final int READ_TIMEOUT_MILLIS = 3_000;
    public static final int RESPONSE_SIZE_LIMIT_BYTES = 64 * 1024;
    public static final int CLOCK_SKEW_SECONDS = 60;
    public static final long JWK_CACHE_MILLIS = 5 * 60 * 1_000L;
    public static final long REFRESH_AHEAD_MILLIS = 30_000;
    public static final long RATE_LIMIT_MILLIS = 30_000;
    public static final long CACHE_REFRESH_TIMEOUT_MILLIS = 2L * (CONNECT_TIMEOUT_MILLIS + READ_TIMEOUT_MILLIS);

    public OidcConfiguration {
        issuer = httpUri(issuer == null ? null : issuer.toString(), true);
        audience = required(audience);
        if (jwsAlgorithms == null || jwsAlgorithms.isEmpty()) {
            throw new IllegalArgumentException("OIDC asymmetric algorithms are required");
        }
        jwsAlgorithms = Set.copyOf(jwsAlgorithms);
        for (String name : jwsAlgorithms) {
            JWSAlgorithm algorithm = JWSAlgorithm.parse(name);
            if (JWSAlgorithm.Family.HMAC_SHA.contains(algorithm)
                || !DefaultJWSVerifierFactory.SUPPORTED_ALGORITHMS.contains(algorithm)) {
                throw new IllegalArgumentException("Unsupported OIDC asymmetric algorithm");
            }
        }
        if (jwksUri != null) {
            jwksUri = httpUri(jwksUri.toString(), false);
        }
    }

    public static OidcConfiguration runtime() {
        return load(System::getProperty, System::getenv);
    }

    static OidcConfiguration load(Function<String, String> properties, Function<String, String> environment) {
        String issuer = value(properties, environment, "issuer", "ISSUER");
        String audience = value(properties, environment, "audience", "AUDIENCE");
        String algorithms = required(value(properties, environment, "jwsAlgorithms", "JWS_ALGORITHMS"));
        String jwks = value(properties, environment, "jwksUri", "JWKS_URI");
        Set<String> names = Arrays.stream(algorithms.split(",", -1))
            .map(OidcConfiguration::required).collect(Collectors.toSet());
        return new OidcConfiguration(httpUri(issuer, true), audience, names,
            jwks == null ? null : httpUri(jwks, false));
    }

    private static String value(Function<String, String> properties, Function<String, String> environment,
        String property, String variable) {
        String value = properties.apply("cubitus.oidc." + property);
        return value != null ? value : environment.apply("CUBITUS_OIDC_" + variable);
    }

    private static String required(String value) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException("Required OIDC configuration is missing or blank");
        }
        return value.trim();
    }

    static URI httpUri(String value, boolean issuer) {
        try {
            URI uri = URI.create(required(value));
            if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                || uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                || (issuer && uri.getRawQuery() != null) || uri.getPort() > 65535) {
                throw new IllegalArgumentException();
            }
            return uri;
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid OIDC HTTP URI");
        }
    }
}
