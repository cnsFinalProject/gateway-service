package com.br.gateway.support;

import java.io.IOException;
import java.io.UncheckedIOException;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;

/**
 * 테스트용 Valkey. 테스트 전체에서 하나를 띄워 같이 쓰고, TestTokens 회원 토큰의 세션(session:7, sid=sess-1)을 넣어 둔다.
 * 이미지는 infrastructure 저장소 local/compose.yaml과 같다.
 */
public final class TestValkey {

    private static final GenericContainer<?> VALKEY = start();

    private TestValkey() {
    }

    public static void register(DynamicPropertyRegistry registry) {
        registry.add("VALKEY_HOST", VALKEY::getHost);
        registry.add("VALKEY_PORT", () -> VALKEY.getMappedPort(6379));
        registry.add("VALKEY_PASSWORD", () -> "");
        registry.add("VALKEY_SSL", () -> false);
    }

    /** user가 로그인할 때 쓰는 세션 키를 흉내 낸다. */
    public static void putSession(String userId, String sid) {
        exec("HSET", "session:" + userId, "sid", sid, "did", "device-1");
    }

    /** user-service의 tokenType 포함 세션 해시(ONBOARDING | USER)를 저장한다. */
    public static void putSession(String userId, String sid, String tokenType) {
        exec("HSET", "session:" + userId, "sid", sid, "tokenType", tokenType, "deviceId", "device-1");
    }

    public static void deleteSession(String userId) {
        exec("DEL", "session:" + userId);
    }

    public static long ttl(String key) {
        return Long.parseLong(execOutput("TTL", key).trim());
    }

    public static void persist(String key) {
        exec("PERSIST", key);
    }

    private static GenericContainer<?> start() {
        GenericContainer<?> container = new GenericContainer<>("valkey/valkey:8.1.13").withExposedPorts(6379);
        container.start();
        return container;
    }

    private static void exec(String... command) {
        execOutput(command);
    }

    private static String execOutput(String... command) {
        String[] cli = new String[command.length + 1];
        cli[0] = "valkey-cli";
        System.arraycopy(command, 0, cli, 1, command.length);
        try {
            var result = VALKEY.execInContainer(cli);
            if (result.getExitCode() != 0) {
                throw new IllegalStateException(result.getStderr());
            }
            return result.getStdout();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    static {
        putSession(TestTokens.USER_ID, TestTokens.SESSION_ID);
    }
}
