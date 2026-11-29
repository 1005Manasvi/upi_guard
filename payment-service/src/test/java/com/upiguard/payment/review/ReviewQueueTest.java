package com.upiguard.payment.review;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.upiguard.payment.auth.AuthService;
import com.upiguard.payment.auth.dto.RegisterRequest;
import com.upiguard.payment.fraud.FraudClient;
import com.upiguard.payment.fraud.FraudDecision;
import com.upiguard.payment.fraud.FraudResult;
import com.upiguard.payment.transfer.TransferService;
import com.upiguard.payment.transfer.dto.TransferRequest;
import com.upiguard.payment.user.UserRepository;
import com.upiguard.payment.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class ReviewQueueTest {

    @MockitoBean FraudClient fraudClient;
    @MockitoBean CaseIntelClient intel;

    @Autowired MockMvc mvc;
    @Autowired AuthService authService;
    @Autowired WalletService walletService;
    @Autowired TransferService transferService;
    @Autowired UserRepository users;
    @Autowired ReviewCaseRepository cases;
    @Autowired ObjectMapper json;

    @Test
    void adminApiIsClosedToNormalUsers() throws Exception {
        mvc.perform(get("/api/admin/cases").with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_USER"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void flaggedPaymentBecomesACaseThatAnAdminReportsOnAndResolvesOnce() throws Exception {
        Long asha = newUser("asha");
        Long bala = newUser("bala");
        Long admin = newUser("admin");
        walletService.topUp(asha, new BigDecimal("1000.00"));
        when(fraudClient.score(any())).thenReturn(new FraudResult(0.97, FraudDecision.BLOCK,
                List.of(new FraudResult.Reason("receiver_account_age_days", 0.5, 2.1, "Receiver account is 0.5 days old")),
                "test-model"));
        when(intel.writeReport(eq(ReviewCase.Kind.TRANSACTION), any()))
                .thenReturn(new CaseIntelClient.ReportResult("## Summary\nLooks like a mule.", "test-llm"));

        UUID txId = transferService.transfer(asha, pay(bala, "900.00"), "key-case-0001").transaction().id();
        long caseId = cases.findAll().stream().filter(c -> txId.equals(c.getTransactionId()))
                .findFirst().orElseThrow().getId();

        mvc.perform(get("/api/admin/cases").with(admin(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem((int) caseId)));

        mvc.perform(post("/api/admin/cases/{id}/report", caseId).with(admin(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transaction.fraudDecision").value("BLOCK"))
                .andExpect(jsonPath("$.transaction.reasons[0].feature").value("receiver_account_age_days"))
                .andExpect(jsonPath("$.report").value(startsWith("## Summary")))
                .andExpect(jsonPath("$.reportSource").value("test-llm"));

        String resolve = """
                {"outcome":"CONFIRMED_FRAUD","note":"Receiver is a known mule"}""";
        mvc.perform(post("/api/admin/cases/{id}/resolve", caseId).with(admin(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(resolve))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED_FRAUD"))
                .andExpect(jsonPath("$.resolvedBy").value(admin));

        mvc.perform(post("/api/admin/cases/{id}/resolve", caseId).with(admin(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(resolve))
                .andExpect(status().isConflict());
    }

    @Test
    void allowedPaymentOpensNoCase() {
        Long asha = newUser("asha");
        Long bala = newUser("bala");
        walletService.topUp(asha, new BigDecimal("100.00"));
        when(fraudClient.score(any())).thenReturn(new FraudResult(0.01, FraudDecision.ALLOW, List.of(), "test-model"));

        UUID txId = transferService.transfer(asha, pay(bala, "10.00"), "key-case-allow").transaction().id();

        assertEquals(0, cases.findAll().stream().filter(c -> txId.equals(c.getTransactionId())).count());
    }

    @Test
    void sameRingFoundTwiceIsOneCase() throws Exception {
        Long asha = newUser("asha");
        Long bala = newUser("bala");
        walletService.topUp(asha, new BigDecimal("100.00"));
        when(fraudClient.score(any())).thenReturn(new FraudResult(0.01, FraudDecision.ALLOW, List.of(), "test-model"));
        transferService.transfer(asha, pay(bala, "10.00"), "key-ring-00001"); // so the scan has edges to send

        String fingerprint = UUID.randomUUID().toString().replace("-", "");
        when(intel.findRings(any())).thenReturn(json.readTree("""
                {"rings":[{"fingerprint":"%s","score":0.9,"mules":[{"wallet":1}],"collectors":[2],
                           "victims":[3,4,5],"paise_to_collectors":100000,"tx_ids":[]}]}""".formatted(fingerprint)));

        mvc.perform(post("/api/admin/rings/scan").with(admin(newUser("admin"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.casesOpened").value(1));
        mvc.perform(post("/api/admin/rings/scan").with(admin(newUser("admin"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.casesOpened").value(0));

        assertEquals(1, cases.findAll().stream().filter(c -> fingerprint.equals(c.getRingFingerprint())).count());
    }

    private static RequestPostProcessor admin(Long userId) {
        return jwt().jwt(j -> j.subject(userId.toString()))
                .authorities(new SimpleGrantedAuthority("SCOPE_ADMIN"));
    }

    private Long newUser(String name) {
        String email = name + "-" + UUID.randomUUID().toString().substring(0, 8) + "@test.com";
        authService.register(new RegisterRequest(name, email, "password123"));
        return users.findByEmail(email).orElseThrow().getId();
    }

    private TransferRequest pay(Long receiverUserId, String amount) {
        return new TransferRequest(walletService.getMyWallet(receiverUserId).upiId(), new BigDecimal(amount), null);
    }
}
