package com.br.gateway.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;

import org.springframework.test.context.DynamicPropertyRegistry;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

/**
 * 테스트용 토큰. user와 admin이 발급할 토큰 모양(iss, typ, sub, sid)을 흉내 내 RS256으로 서명한다.
 * typ이 ADMIN이면 admin 키와 iss를, 나머지는 user 키와 iss를 쓴다.
 * 키는 테스트를 돌릴 때마다 새로 만들고, 공개 키 PEM을 임시 파일로 써서 gateway 설정에 넣는다.
 */
public final class TestTokens {

    public static final String USER_ID = "7";
    public static final String SIGNUP_ID = "s-7";
    public static final String SESSION_ID = "sess-1";
    public static final String USER_ISSUER = "baroborrow-user";
    public static final String ADMIN_ISSUER = "baroborrow-admin";

    private static final KeyPair USER_KEYS = newKeyPair();
    private static final KeyPair ADMIN_KEYS = newKeyPair();
    private static final KeyPair OTHER_KEYS = newKeyPair();
    private static final Path USER_PUBLIC_KEY = writePublicKey(USER_KEYS);
    private static final Path ADMIN_PUBLIC_KEY = writePublicKey(ADMIN_KEYS);

    private TestTokens() {
    }

    public static void register(DynamicPropertyRegistry registry) {
        registry.add("JWT_USER_PUBLIC_KEY_LOCATION", () -> USER_PUBLIC_KEY.toUri().toString());
        registry.add("JWT_ADMIN_PUBLIC_KEY_LOCATION", () -> ADMIN_PUBLIC_KEY.toUri().toString());
    }

    /** typ이 NONE이면 null(토큰 없음). */
    public static String of(String typ) {
        return "NONE".equals(typ) ? null : sign(keyOf(typ), claims(typ, Instant.now().plusSeconds(600)));
    }

    public static String expired(String typ) {
        return sign(keyOf(typ), claims(typ, Instant.now().minusSeconds(600)));
    }

    public static String signedByOtherKey(String typ) {
        return sign(OTHER_KEYS.getPrivate(), claims(typ, Instant.now().plusSeconds(600)));
    }

    /** user 키로 서명하고 iss와 typ을 마음대로 정한 토큰. iss가 null이면 넣지 않는다. */
    public static String signedByUserKey(String iss, String typ) {
        return sign(USER_KEYS.getPrivate(), withIssuer(iss, typ));
    }

    /** admin 키로 서명하고 iss와 typ을 마음대로 정한 토큰. */
    public static String signedByAdminKey(String iss, String typ) {
        return sign(ADMIN_KEYS.getPrivate(), withIssuer(iss, typ));
    }

    /** 회원 번호와 세션 번호를 정한 토큰. 세션 확인 테스트에서 쓴다. */
    public static String token(String typ, String userId, String sid) {
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
                .issuer(issuerOf(typ)).subject(userId).claim("typ", typ).expirationTime(Date.from(Instant.now().plusSeconds(600)));
        if (sid != null) {
            builder.claim("sid", sid);
        }
        return sign(keyOf(typ), builder.build());
    }

    public static String withoutTyp() {
        return sign(USER_KEYS.getPrivate(), new JWTClaimsSet.Builder()
                .issuer(USER_ISSUER).subject(USER_ID).expirationTime(Date.from(Instant.now().plusSeconds(600))).build());
    }

    public static String withoutExp(String typ) {
        return sign(keyOf(typ), new JWTClaimsSet.Builder(claims(typ, Instant.now().plusSeconds(600)))
                .expirationTime(null).build());
    }

    public static String withoutSub(String typ) {
        return sign(keyOf(typ), new JWTClaimsSet.Builder(claims(typ, Instant.now().plusSeconds(600)))
                .subject(null).build());
    }

    private static String issuerOf(String typ) {
        return "ADMIN".equals(typ) ? ADMIN_ISSUER : USER_ISSUER;
    }

    private static PrivateKey keyOf(String typ) {
        return ("ADMIN".equals(typ) ? ADMIN_KEYS : USER_KEYS).getPrivate();
    }

    private static JWTClaimsSet withIssuer(String iss, String typ) {
        return new JWTClaimsSet.Builder(claims(typ, Instant.now().plusSeconds(600))).issuer(iss).build();
    }

    private static JWTClaimsSet claims(String typ, Instant expiresAt) {
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
                .issuer(issuerOf(typ))
                .subject("SIGNUP".equals(typ) ? SIGNUP_ID : USER_ID)
                .claim("typ", typ)
                .issueTime(Date.from(expiresAt.minusSeconds(1800)))
                .expirationTime(Date.from(expiresAt));
        if ("ONBOARDING".equals(typ) || "USER".equals(typ)) {
            builder.claim("sid", SESSION_ID);
        }
        return builder.build();
    }

    private static String sign(PrivateKey key, JWTClaimsSet claims) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
            jwt.sign(new RSASSASigner(key));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static KeyPair newKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Path writePublicKey(KeyPair keys) {
        String pem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(keys.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----\n";
        try {
            Path file = Files.createTempFile("gateway-test-jwt", ".pem");
            file.toFile().deleteOnExit();
            return Files.writeString(file, pem);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
