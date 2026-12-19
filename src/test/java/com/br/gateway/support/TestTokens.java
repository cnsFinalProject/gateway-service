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
 * 테스트용 토큰. user가 발급할 토큰 모양(가안: typ, sub, sid)을 흉내 내 RS256으로 서명한다.
 * 키는 테스트를 돌릴 때마다 새로 만들고, 공개 키 PEM을 임시 파일로 써서 gateway 설정에 넣는다.
 */
public final class TestTokens {

    public static final String USER_ID = "7";
    public static final String SIGNUP_ID = "s-7";
    public static final String SESSION_ID = "sess-1";

    private static final KeyPair KEYS = newKeyPair();
    private static final KeyPair OTHER_KEYS = newKeyPair();
    private static final Path PUBLIC_KEY = writePublicKey();

    private TestTokens() {
    }

    public static void register(DynamicPropertyRegistry registry) {
        registry.add("JWT_USER_PUBLIC_KEY_LOCATION", () -> PUBLIC_KEY.toUri().toString());
    }

    /** typ이 NONE이면 null(토큰 없음). */
    public static String of(String typ) {
        return "NONE".equals(typ) ? null : sign(KEYS.getPrivate(), claims(typ, Instant.now().plusSeconds(600)));
    }

    public static String expired(String typ) {
        return sign(KEYS.getPrivate(), claims(typ, Instant.now().minusSeconds(600)));
    }

    public static String signedByOtherKey(String typ) {
        return sign(OTHER_KEYS.getPrivate(), claims(typ, Instant.now().plusSeconds(600)));
    }

    /** 회원 번호와 세션 번호를 정한 토큰. 세션 확인 테스트에서 쓴다. */
    public static String token(String typ, String userId, String sid) {
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
                .subject(userId).claim("typ", typ).expirationTime(Date.from(Instant.now().plusSeconds(600)));
        if (sid != null) {
            builder.claim("sid", sid);
        }
        return sign(KEYS.getPrivate(), builder.build());
    }

    public static String withoutTyp() {
        return sign(KEYS.getPrivate(), new JWTClaimsSet.Builder()
                .subject(USER_ID).expirationTime(Date.from(Instant.now().plusSeconds(600))).build());
    }

    public static String withoutExp(String typ) {
        return sign(KEYS.getPrivate(), new JWTClaimsSet.Builder(claims(typ, Instant.now().plusSeconds(600)))
                .expirationTime(null).build());
    }

    public static String withoutSub(String typ) {
        return sign(KEYS.getPrivate(), new JWTClaimsSet.Builder(claims(typ, Instant.now().plusSeconds(600)))
                .subject(null).build());
    }

    private static JWTClaimsSet claims(String typ, Instant expiresAt) {
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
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

    private static Path writePublicKey() {
        String pem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(KEYS.getPublic().getEncoded())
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
