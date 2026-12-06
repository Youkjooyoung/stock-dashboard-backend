package com.stock.dashboard;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

// actuator 노출만 확인하므로 DB 마이그레이션은 돌리지 않는다(Docker 없는 단위 테스트 단계에서도 실행).
@SpringBootTest(properties = "spring.flyway.enabled=false")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("Actuator 엔드포인트 노출 확인")
class ActuatorEndpointsTest {

	@Autowired
	private MockMvc mockMvc;

	@Test
	@DisplayName("GET /actuator/health → 200 & status=UP")
	void healthEndpointExposed() throws Exception {
		mockMvc.perform(get("/actuator/health"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("UP"));
	}

	@Test
	@WithMockUser(roles = "ADMIN")
	@DisplayName("health 말고는 노출하지 않는다(info·prometheus 는 관리자에게도 404)")
	void onlyHealthExposed() throws Exception {
		mockMvc.perform(get("/actuator/info")).andExpect(status().isNotFound());
		mockMvc.perform(get("/actuator/prometheus")).andExpect(status().isNotFound());
	}
}
