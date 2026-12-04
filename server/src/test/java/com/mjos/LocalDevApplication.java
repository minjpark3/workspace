package com.mjos;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Docker 없이 IntelliJ에서 바로 실행하는 로컬 개발용 진입점.
 *  - PostgreSQL을 설치하지 않아도 내장 PostgreSQL이 뜬다 (데이터는 ~/.mjos-local-v2/pgdata 에 유지)
 *  - 프로젝트 루트(mj-os/)의 .env 를 자동으로 읽는다
 *  - IntelliJ DB 도구 접속: jdbc:postgresql://localhost:15432/postgres  (user: postgres, 비밀번호 없음)
 *
 * 실행: 이 파일 열고 main 옆 ▶ 클릭   또는   ./mvnw spring-boot:test-run
 * 데이터 초기화: 서버 끄고 rm -rf ~/.mjos-local-v2
 */
public class LocalDevApplication {

    public static void main(String[] args) {
        try (var ignored = new java.net.ServerSocket(8080)) {
            // 8080이 비어 있으면 통과
        } catch (IOException e) {
            System.err.println("""

                    ⚠️  MJ OS 가 이미 실행 중입니다 (8080 포트 사용 중).
                       → 브라우저에서 http://localhost:8080 을 그대로 쓰거나,
                       → 다른 터미널/IntelliJ 에서 켜둔 서버를 끄고(Ctrl+C) 다시 실행하세요.
                       확인: lsof -i :8080
                    """);
            System.exit(1);
        }
        System.setProperty("mjos.media.dir", Path.of(System.getProperty("user.home"), ".mjos-local-v2", "media").toString());
        System.setProperty("mjos.dev-console", "true"); // 같은 컴퓨터에서는 API 키 없이 허용
        System.setProperty("spring.config.import",
                "optional:file:./.env[.properties],optional:file:../.env[.properties]");
        SpringApplication.from(MjosApplication::main).with(LocalDatabase.class).run(args);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class LocalDatabase {

        @Bean(destroyMethod = "close")
        EmbeddedPostgres embeddedPostgres() throws IOException {
            Path dir = Path.of(System.getProperty("user.home"), ".mjos-local-v2", "pgdata");
            Files.createDirectories(dir);
            return EmbeddedPostgres.builder()
                    .setDataDirectory(dir)
                    .setCleanDataDirectory(false)
                    .setPort(15432)
                    .start();
        }

        @Bean
        DataSource dataSource(EmbeddedPostgres pg) {
            return pg.getPostgresDatabase();
        }
    }
}
