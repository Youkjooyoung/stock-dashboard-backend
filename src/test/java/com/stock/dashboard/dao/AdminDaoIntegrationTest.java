package com.stock.dashboard.dao;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;

@MybatisTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED) // 두 트랜잭션을 직접 열어 잠금을 확인한다
@EnabledIfEnvironmentVariable(
        named = "RUN_INTEGRATION_TESTS",
        matches = "true",
        disabledReason = "Testcontainers 통합 테스트는 CI(Ubuntu) 또는 RUN_INTEGRATION_TESTS=true 환경에서만 실행")
@DisplayName("AdminDao 통합 테스트 — Testcontainers (MySQL 8)")
class AdminDaoIntegrationTest {

    @Autowired private AdminDao adminDao;
    @Autowired private DataSource dataSource;
    @Autowired private PlatformTransactionManager txManager;

    private final String email = "admin-lock-" + UUID.randomUUID() + "@test.com";

    @AfterEach
    void cleanup() {
        new JdbcTemplate(dataSource).update("DELETE FROM USERS WHERE EMAIL = ?", email);
    }

    @Test
    @DisplayName("[보안] 권한 변경 트랜잭션의 관리자 수 조회는 잠금을 잡아, 동시에 들어온 두 번째 조회는 기다린다(관리자 0명 방지)")
    void countActiveAdmins_locksAdminRows() throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO USERS (EMAIL, PASSWORD, ROLE, EMAIL_VERIFIED, CREATED_AT) VALUES (?, 'x', 'ADMIN', 'Y', NOW())", email);

        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TransactionTemplate tx = new TransactionTemplate(txManager);

        CompletableFuture<Void> first = CompletableFuture.runAsync(() -> tx.executeWithoutResult(s -> {
            adminDao.countActiveAdmins();
            locked.countDown();
            try { release.await(10, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }));
        locked.await(10, TimeUnit.SECONDS);

        try {
            assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
                new JdbcTemplate(dataSource).execute("SET SESSION innodb_lock_wait_timeout = 1");
                adminDao.countActiveAdmins();
            })).isInstanceOf(DataAccessException.class);
        } finally {
            release.countDown();
            first.get(10, TimeUnit.SECONDS);
        }
    }
}
