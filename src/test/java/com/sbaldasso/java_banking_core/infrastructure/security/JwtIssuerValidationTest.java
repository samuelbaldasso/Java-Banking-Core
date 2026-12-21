package com.sbaldasso.java_banking_core.infrastructure.security;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The decoder must refuse a correctly signed token from another issuer.
 */
class JwtIssuerValidationTest {

    private static final String ISSUER = "http://localhost:8180/realms/banking-realm";

    private HttpServer jwkServer;
    private RSAKey key;
    private JwtDecoder decoder;

    @BeforeEach
    void setUp() throws Exception {
        key = new RSAKeyGenerator(2048).keyID("test-key").generate();
        byte[] jwks = new JWKSet(key.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);

        jwkServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        jwkServer.createContext("/certs", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, jwks.length);
            exchange.getResponseBody().write(jwks);
            exchange.close();
        });
        jwkServer.start();

        SecurityConfig config = new SecurityConfig();
        ReflectionTestUtils.setField(config, "issuerUri", ISSUER);
        ReflectionTestUtils.setField(config, "jwkSetUri",
                "http://localhost:" + jwkServer.getAddress().getPort() + "/certs");
        decoder = config.jwtDecoder();
    }

    @AfterEach
    void tearDown() {
        jwkServer.stop(0);
    }

    @Test
    void shouldAcceptTokenFromConfiguredIssuer() throws Exception {
        assertEquals(ISSUER, decoder.decode(token(ISSUER)).getIssuer().toString());
    }

    @Test
    void shouldRejectTokenFromAnotherIssuer() throws Exception {
        String token = token("http://localhost:8180/realms/another-realm");

        assertThrows(JwtValidationException.class, () -> decoder.decode(token));
    }

    private String token(String issuer) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .subject("user-1")
                .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }
}
