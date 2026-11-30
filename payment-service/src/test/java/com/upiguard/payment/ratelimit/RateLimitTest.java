package com.upiguard.payment.ratelimit;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "app.rate-limit.login.capacity=3",
        "app.rate-limit.money.capacity=2",
})
@AutoConfigureMockMvc
class RateLimitTest {

    private static final String BAD_LOGIN = "{\"email\":\"nobody@test.com\",\"password\":\"wrong-password\"}";

    @Autowired MockMvc mvc;

    @Test
    void loginIsLimitedPerClientIp() throws Exception {
        for (int i = 0; i < 3; i++) {
            mvc.perform(post("/api/auth/login").with(from("203.0.113.7"))
                            .contentType(MediaType.APPLICATION_JSON).content(BAD_LOGIN))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/api/auth/login").with(from("203.0.113.7"))
                        .contentType(MediaType.APPLICATION_JSON).content(BAD_LOGIN))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "20"))
                .andExpect(jsonPath("$.detail", containsString("Try again in 20 seconds")));

        // Another client is unaffected.
        mvc.perform(post("/api/auth/login").with(from("198.51.100.9"))
                        .contentType(MediaType.APPLICATION_JSON).content(BAD_LOGIN))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void moneyMovementIsLimitedPerUser() throws Exception {
        String asha = register("asha");
        String bala = register("bala");

        for (int i = 0; i < 2; i++) topUp(asha).andExpect(status().isOk());
        topUp(asha).andExpect(status().isTooManyRequests());

        // Same IP, different user: own bucket.
        topUp(bala).andExpect(status().isOk());
    }

    private org.springframework.test.web.servlet.ResultActions topUp(String token) throws Exception {
        return mvc.perform(post("/api/wallet/topup").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":10}"));
    }

    private String register(String name) throws Exception {
        String body = """
                {"fullName":"%s","email":"%s-%s@test.com","password":"password123"}
                """.formatted(name, name, UUID.randomUUID().toString().substring(0, 8));
        String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(json, "$.accessToken");
    }

    private static RequestPostProcessor from(String ip) {
        return request -> {
            request.setRemoteAddr(ip);
            return request;
        };
    }
}
