package com.upiguard.payment.auth;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "app.login-lockout.max-failures=3")
@AutoConfigureMockMvc
class LoginLockoutTest {

    @Autowired MockMvc mvc;

    @Test
    void guessesFromManyIpsLockTheAccountEvenForTheRightPassword() throws Exception {
        String email = register();

        // Each guess from a different IP, so the per-IP rate limit never sees more than one.
        for (int i = 1; i <= 3; i++) {
            login(email, "wrong-password", "203.0.113." + i).andExpect(status().isUnauthorized());
        }
        login(email, "password123", "198.51.100.1")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "900"))
                .andExpect(jsonPath("$.detail", containsString("Try again in 15 minutes")));
    }

    @Test
    void unknownEmailsLockExactlyLikeRealOnes() throws Exception {
        String unknown = "nobody-" + UUID.randomUUID() + "@test.com";
        for (int i = 0; i < 3; i++) {
            login(unknown, "wrong-password", "203.0.113.50").andExpect(status().isUnauthorized());
        }
        // Same 429 as a real account, so a lock doesn't reveal whether the email is registered.
        login(unknown, "wrong-password", "203.0.113.50")
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.detail", containsString("Too many failed login attempts")));
    }

    @Test
    void aSuccessfulLoginResetsTheCount() throws Exception {
        String email = register();
        login(email, "wrong-password", "203.0.113.60").andExpect(status().isUnauthorized());
        login(email, "wrong-password", "203.0.113.61").andExpect(status().isUnauthorized());
        login(email, "password123", "203.0.113.62").andExpect(status().isOk());

        login(email, "wrong-password", "203.0.113.63").andExpect(status().isUnauthorized());
        login(email, "wrong-password", "203.0.113.64").andExpect(status().isUnauthorized());
        login(email, "password123", "203.0.113.65").andExpect(status().isOk());
    }

    private ResultActions login(String email, String password, String ip) throws Exception {
        return mvc.perform(post("/api/auth/login")
                .with(r -> { r.setRemoteAddr(ip); return r; })
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password)));
    }

    private String register() throws Exception {
        String email = "lock-" + UUID.randomUUID().toString().substring(0, 8) + "@test.com";
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"Lock Test\",\"email\":\"%s\",\"password\":\"password123\"}".formatted(email)))
                .andExpect(status().isCreated());
        return email;
    }
}
