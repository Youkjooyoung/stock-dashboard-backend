package com.stock.dashboard.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;

@DisplayName("CacheConfig")
class CacheConfigTest {

	@Test
	@DisplayName("서버 메모리 캐시(ConcurrentMapCacheManager)에 시세 캐시 2개를 만든다")
	void inMemoryCacheManager() {
		new ApplicationContextRunner()
				.withUserConfiguration(CacheConfig.class)
				.run(ctx -> {
					CacheManager cacheManager = ctx.getBean(CacheManager.class);
					assertThat(cacheManager).isInstanceOf(ConcurrentMapCacheManager.class);
					assertThat(cacheManager.getCacheNames())
							.containsExactlyInAnyOrder("latestPrices", "priceByTicker");
				});
	}
}
