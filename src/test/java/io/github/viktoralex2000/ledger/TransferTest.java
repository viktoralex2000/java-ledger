package io.github.viktoralex2000.ledger;

import io.github.viktoralex2000.ledger.dto.CreateWalletRequest;
import io.github.viktoralex2000.ledger.dto.RegisterRequest;
import io.github.viktoralex2000.ledger.dto.TransferRequest;
import io.github.viktoralex2000.ledger.model.ExchangeRateEntity;
import io.github.viktoralex2000.ledger.model.WalletEntity;
import io.github.viktoralex2000.ledger.repository.*;
import io.github.viktoralex2000.ledger.service.FxService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest //Поднять приложение целиком
@AutoConfigureMockMvc //Эмулятор запросов MockMvc
@ActiveProfiles("test") //Использовать настройки из application-test.properties
@Transactional //Вешает аннотацию транзакции на каждый тестовый метод. В конце теста она делает ROLLBACK
//Это нужно для удаления всех изменений сделанных предыдущими вызванными тестовыми методами.
public class TransferTest {
    @Autowired
    MockMvc mockMvc;
    @Autowired
    ObjectMapper objectMapper;
    @Autowired
    UserRepository userRepository;
    @Autowired
    WalletRepository walletRepository;
    @Autowired
    TransferRepository transferRepository;
    @Autowired
    LedgerEntryRepository ledgerEntryRepository;
    @Autowired
    OutboxEventRepository outboxEventRepository;
    @Autowired
    ExchangeRateRepository exchangeRateRepository;
    @Autowired
    FxService fxService;

    @BeforeEach
    public void beforeEach() {
        ExchangeRateEntity rate = new ExchangeRateEntity();
        rate.setBaseCurrency("SUR");
        rate.setQuoteCurrency("ILS");
        rate.setRate(new BigDecimal("6"));
        exchangeRateRepository.save(rate);

        fxService.refresh();
    }

    //Тесты

    @Test
    public void successfulTransfer_SameCurrency() throws Exception {
        String token1 = registerAndGetToken();
        String token2 = registerAndGetToken();
        Long walletId1 = createWallet("SUR", token1);
        Long walletId2 = createWallet("SUR", token2);
        topUpWallet(walletId1, new BigDecimal("500.00"));
        JsonNode transfer = performTransfer(token1, walletId1, walletId2, UUID.randomUUID().toString(), new BigDecimal(300));

        assertEquals("COMPLETED", transfer.get("status").asText());
        assertEquals("SUR", transfer.get("currency").asText());
        assertEquals(0, transfer.get("amount").decimalValue().compareTo(new BigDecimal("300.00")));
        assertEquals(0, transfer.get("fee").decimalValue().compareTo(BigDecimal.ZERO));

        assertEquals(0, walletRepository.findById(walletId1).orElseThrow().getBalance().compareTo(new BigDecimal("200.00")));
        assertEquals(0, walletRepository.findById(walletId2).orElseThrow().getBalance().compareTo(new BigDecimal("300.00")));

        assertEquals(2, ledgerEntryRepository.count());

        // Получаем ID созданного перевода из ответа
        long transferId = transfer.get("id").asLong();
        // Проверяем, что в базе есть событие TRANSFER_COMPLETED для этого перевода
        boolean hasOutboxEvent = outboxEventRepository.findAll().stream()
                .anyMatch(event -> "TRANSFER_COMPLETED".equals(event.getEventType())
                        && String.valueOf(transferId).equals(event.getAggregateId()));

        assertTrue(hasOutboxEvent, "Outbox event TRANSFER_COMPLETED was not found");
    }

    /*@Test
    public void successfulTransfer_DifferentCurrency() throws Exception {

    }

    @Test
    public void idempotentReplay() throws Exception {

    }

    @Test
    public void insufficientFunds() throws Exception {

    }

    @Test
    public void unauthorizedTransfer() throws Exception {

    }

    @Test
    public void transferToSelf() throws Exception {

    }

    @Test
    public void rateLimitingTest() throws Exception {

    }*/

    //Вспомогательные методы
    private String registerAndGetToken() throws Exception {
        RegisterRequest registerRequest = new RegisterRequest(
                "firstName",
                "lastName",
                UUID.randomUUID() + "@test.com",
                "password");
        MvcResult result = mockMvc.perform(MockMvcRequestBuilders.post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(registerRequest)))
                .andExpect(MockMvcResultMatchers.status().isCreated())
                .andReturn();
        String responseString = result.getResponse().getContentAsString();
        JsonNode jsonNode = objectMapper.readTree(responseString);
        return jsonNode.get("accessToken").asText();
    }

    private Long createWallet(String currency, String token) throws Exception {
        CreateWalletRequest createWalletRequest = new CreateWalletRequest(currency);
        MvcResult result = mockMvc.perform(MockMvcRequestBuilders.post("/api/wallet/create")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createWalletRequest)))
                .andExpect(MockMvcResultMatchers.status().isCreated())
                .andReturn();
        String responseString = result.getResponse().getContentAsString();
        JsonNode jsonNode = objectMapper.readTree(responseString);
        return jsonNode.get("id").asLong();
    }

    private void topUpWallet(Long walletId, BigDecimal amount) {
        WalletEntity wallet = walletRepository.findById(walletId)
                .orElseThrow(() -> new RuntimeException("Wallet not found for top up"));
        wallet.setBalance(amount);
        walletRepository.save(wallet);
    }

    private JsonNode performTransfer(String token, Long fromId, Long toId, String key, BigDecimal amount)
            throws Exception {
        TransferRequest transferRequest = new TransferRequest(fromId, toId, amount);
        MvcResult result = mockMvc.perform(MockMvcRequestBuilders.post("/api/transfer/execute")
                        .header("Authorization", "Bearer " + token)
                        .header("X-Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(transferRequest)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        String responseString = result.getResponse().getContentAsString();
        return objectMapper.readTree(responseString);
    }

    //Каждый тест будет состоять из двух частей:
    //  1) Подготовка
    //  2) Вызов
    //  3) Проверка

}
