package com.incidentlab.alerts;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.Filter;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

@SpringJUnitWebConfig(OperatorSecurityTest.TestConfig.class)
class OperatorSecurityTest {
    @Autowired
    WebApplicationContext context;

    @Autowired
    Filter springSecurityFilterChain;

    MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(springSecurityFilterChain).build();
    }

    @Test
    void alertRoutesRequireAnIncidentRoleAndWebhookRemainsAvailable() throws Exception {
        mvc.perform(get("/alerts")).andExpect(status().isUnauthorized());
        mvc.perform(get("/alerts").header("Authorization", "Bearer unrelated")).andExpect(status().isForbidden());
        mvc.perform(put("/alerts/episode/acknowledgement").header("Authorization", "Bearer incident-operator"))
                .andExpect(status().isOk());
        mvc.perform(post("/webhooks/alertmanager")).andExpect(status().isOk());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableWebSecurity
    @Import({OperatorSecurity.class, Routes.class})
    static class TestConfig {
        @Bean
        JwtDecoder jwtDecoder() {
            return role -> Jwt.withTokenValue(role)
                    .header("alg", "RS256")
                    .subject("test-user")
                    .claim("incident_roles", List.of(role))
                    .build();
        }
    }

    @RestController
    static class Routes {
        @GetMapping("/alerts")
        String alerts() { return "alerts"; }

        @PutMapping("/alerts/episode/acknowledgement")
        String acknowledge() { return "acknowledged"; }

        @PostMapping("/webhooks/alertmanager")
        String webhook() { return "received"; }
    }
}
