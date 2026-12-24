package com.incidentlab.incidents;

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
    void operatorCanResolveButOnlyCommanderCanDecide() throws Exception {
        var resolution = "/incidents/example/resolution";
        var decision = "/incidents/example/commander-recommendation/decision";
        mvc.perform(put(resolution)).andExpect(status().isUnauthorized());
        mvc.perform(put(resolution).header("Authorization", "Bearer unrelated")).andExpect(status().isForbidden());
        mvc.perform(put(resolution).header("Authorization", "Bearer incident-operator")).andExpect(status().isOk());
        mvc.perform(put(decision).header("Authorization", "Bearer incident-operator")).andExpect(status().isForbidden());
        mvc.perform(put(decision).header("Authorization", "Bearer incident-commander")).andExpect(status().isOk());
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
        @PutMapping("/incidents/example/resolution")
        String resolve() { return "resolved"; }

        @PutMapping("/incidents/example/commander-recommendation/decision")
        String decide() { return "decided"; }
    }
}
