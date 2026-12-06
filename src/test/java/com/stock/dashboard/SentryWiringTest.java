package com.stock.dashboard;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import io.sentry.Sentry;
import io.sentry.logback.SentryAppender;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

// 운영과 같은 sentry.* 설정이면 log.error 가 Sentry 로 가는 appender 가 붙고, 개인정보 전송은 꺼져 있어야 한다.
// DSN 은 닫힌 로컬 포트를 가리키는 더미 값이다(실제로 전송되지 않는다).
@SpringBootTest(properties = {
		"spring.flyway.enabled=false",
		"sentry.dsn=http://public@127.0.0.1:9/1",
		"sentry.send-default-pii=false",
		"sentry.logging.minimum-event-level=error",
		"sentry.logging.minimum-breadcrumb-level=warn"
})
@ActiveProfiles("test")
@DisplayName("Sentry 오류 알림 연결")
class SentryWiringTest {

	@AfterAll
	static void closeSentry() {
		Sentry.close();
	}

	@Test
	@DisplayName("DSN 이 있으면 루트 로거에 SentryAppender 가 붙고 send-default-pii 는 false")
	void sentryAppenderAttached() {
		Logger root = ((LoggerContext) LoggerFactory.getILoggerFactory()).getLogger(Logger.ROOT_LOGGER_NAME);
		List<Object> appenders = new ArrayList<>();
		root.iteratorForAppenders().forEachRemaining(appenders::add);

		assertThat(appenders).anyMatch(SentryAppender.class::isInstance);
		assertThat(Sentry.isEnabled()).isTrue();
		assertThat(Sentry.getCurrentScopes().getOptions().isSendDefaultPii()).isFalse();
	}
}
