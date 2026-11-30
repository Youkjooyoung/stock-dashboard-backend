package com.stock.dashboard;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

// Redis·메일 health 검사는 끈다(management.health.redis/mail.enabled=false, application-prod.properties).
@SpringBootApplication
@EnableScheduling
@EnableAsync
public class StockDashboardApplication {

	public static void main(String[] args) {
		SpringApplication.run(StockDashboardApplication.class, args);
	}

}
