package io.github.viktoralex2000.ledger;

import io.github.viktoralex2000.ledger.dto.CreateWalletRequest;
import io.github.viktoralex2000.ledger.dto.RegisterRequest;
import io.github.viktoralex2000.ledger.dto.TransferRequest;
import io.github.viktoralex2000.ledger.messaging.OutboxPoller;
import io.github.viktoralex2000.ledger.model.ExchangeRateEntity;
import io.github.viktoralex2000.ledger.model.WalletEntity;
import io.github.viktoralex2000.ledger.repository.*;
import io.github.viktoralex2000.ledger.service.FxService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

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
    @MockitoBean
    private KafkaTemplate<String, Object> kafkaTemplate;
    @MockitoBean
    private OutboxPoller outboxPoller;
    @MockitoBean
    private RedisTemplate<String, Object> redisTemplate;

    private Map<String, Object> fakeRedisStorage;

    @BeforeEach
    public void beforeEach() {
        //Добавление валюты
        ExchangeRateEntity rate = new ExchangeRateEntity();
        rate.setBaseCurrency("SUR");
        rate.setQuoteCurrency("ILS");
        rate.setRate(new BigDecimal("6.00"));
        exchangeRateRepository.save(rate);
        fxService.refresh();

        //Настройка фейкового Redis
        fakeRedisStorage = new ConcurrentHashMap<>();
        ValueOperations<String, Object> valueOps = Mockito.mock(ValueOperations.class);
        Mockito.when(redisTemplate.opsForValue()).thenReturn(valueOps);

        //Имитируем get()
        Mockito.when(valueOps.get(ArgumentMatchers.anyString()))
                .thenAnswer(invocation -> {
                    String key = invocation.getArgument(0);
                    return fakeRedisStorage.get(key);
                });

        //Имитируем setIfAbsent()
        Mockito.when(valueOps.setIfAbsent(ArgumentMatchers.anyString(), ArgumentMatchers.any(),
                ArgumentMatchers.any(Duration.class))).thenAnswer(invocation -> {
            String key = invocation.getArgument(0);
            Object value = invocation.getArgument(1);
            // putIfAbsent возвращает null, если ключа не было (мы его заняли)
            return fakeRedisStorage.putIfAbsent(key, value) == null;
        });

        //Имитируем set()
        Mockito.doAnswer(invocation -> {
            String key = invocation.getArgument(0);
            Object value = invocation.getArgument(1);
            fakeRedisStorage.put(key, value);
            return null;
        }).when(valueOps).set(ArgumentMatchers.anyString(), ArgumentMatchers.any(),
                ArgumentMatchers.any(Duration.class));

        //Имитируем delete()
        Mockito.doAnswer(invocation -> {
            String key = invocation.getArgument(0);
            fakeRedisStorage.remove(key);
            return null;
        }).when(redisTemplate).delete(ArgumentMatchers.anyString());

        // 5. Имитируем increment() для RateLimitService
        Mockito.when(valueOps.increment(ArgumentMatchers.anyString())).thenAnswer(invocation -> {
            String key = invocation.getArgument(0);
            // Берем текущее значение (если null, то 0), прибавляем 1 и кладем обратно
            Long currentValue = (Long) fakeRedisStorage.getOrDefault(key, 0L);
            Long newValue = currentValue + 1;
            fakeRedisStorage.put(key, newValue);
            return newValue;
        });

        // 6. Имитируем expire() для RateLimitService
        Mockito.when(redisTemplate.expire(ArgumentMatchers.anyString(), ArgumentMatchers.any(Duration.class)))
                .thenReturn(true);


    }

//Тесты

    @Test
    public void successfulTransfer_SameCurrency() throws Exception {
        String token1 = registerAndGetToken();
        String token2 = registerAndGetToken();
        Long walletId1 = createWallet("SUR", token1);
        Long walletId2 = createWallet("SUR", token2);
        topUpWallet(walletId1, new BigDecimal("500.00"));
        JsonNode transfer = performTransfer(token1, walletId1, walletId2, UUID.randomUUID().toString(), new BigDecimal("300.00"));

        assertEquals("COMPLETED", transfer.get("status").asText());
        assertEquals("SUR", transfer.get("currency").asText());
        assertEquals(0, transfer.get("amount").decimalValue().compareTo(new BigDecimal("300.00")));
        assertEquals(0, transfer.get("fee").decimalValue().compareTo(BigDecimal.ZERO));

        assertEquals(0, walletRepository.findById(walletId1).orElseThrow().getBalance().compareTo(new BigDecimal("200.00")));
        assertEquals(0, walletRepository.findById(walletId2).orElseThrow().getBalance().compareTo(new BigDecimal("300.00")));

        assertEquals(2, ledgerEntryRepository.count());
        assertEquals(1, transferRepository.count());

        // Получаем ID созданного перевода из ответа
        long transferId = transfer.get("id").asLong();
        // Проверяем, что в базе есть событие TRANSFER_COMPLETED для этого перевода
        boolean hasOutboxEvent = outboxEventRepository.findAll().stream()
                .anyMatch(event -> "TRANSFER_COMPLETED".equals(event.getEventType())
                        && String.valueOf(transferId).equals(event.getAggregateId()));

        assertTrue(hasOutboxEvent, "Outbox event TRANSFER_COMPLETED was not found");
    }

    @Test
    public void successfulTransfer_DifferentCurrency() throws Exception {
        String token1 = registerAndGetToken();
        String token2 = registerAndGetToken();
        Long walletId1 = createWallet("SUR", token1);
        Long walletId2 = createWallet("ILS", token2);
        topUpWallet(walletId1, new BigDecimal("2000.00"));
        JsonNode transfer = performTransfer(token1, walletId1, walletId2, UUID.randomUUID().toString(), new BigDecimal("600.00"));

        assertEquals("COMPLETED", transfer.get("status").asText());
        assertEquals("SUR", transfer.get("currency").asText());
        assertEquals(0, transfer.get("amount").decimalValue().compareTo(new BigDecimal("600.00")));
        assertEquals(0, transfer.get("fee").decimalValue().compareTo(BigDecimal.ZERO));
        assertEquals(0, transfer.get("convertedAmount").decimalValue().compareTo(new BigDecimal("3600.00")));

        assertEquals(0, walletRepository.findById(walletId1).orElseThrow().getBalance().compareTo(new BigDecimal("1400.00")));
        assertEquals(0, walletRepository.findById(walletId2).orElseThrow().getBalance().compareTo(new BigDecimal("3600.00")));

        assertEquals(2, ledgerEntryRepository.count());
        assertEquals(1, transferRepository.count());

        long transferId = transfer.get("id").asLong();
        boolean hasOutboxEvent = outboxEventRepository.findAll().stream()
                .anyMatch(event -> "TRANSFER_COMPLETED".equals(event.getEventType())
                        && String.valueOf(transferId).equals(event.getAggregateId()));

        assertTrue(hasOutboxEvent, "Outbox event TRANSFER_COMPLETED was not found");
    }

    @Test
    public void idempotentReplay() throws Exception {
        String token1 = registerAndGetToken();
        String token2 = registerAndGetToken();
        Long walletId1 = createWallet("SUR", token1);
        Long walletId2 = createWallet("SUR", token2);
        topUpWallet(walletId1, new BigDecimal("500.00"));
        String key = UUID.randomUUID().toString();
        JsonNode transfer1 = performTransfer(token1, walletId1, walletId2, key, new BigDecimal("100.00"));
        JsonNode transfer2 = performTransfer(token1, walletId1, walletId2, key, new BigDecimal("100.00"));

        assertEquals("COMPLETED", transfer2.get("status").asText());
        assertEquals(transfer2.get("id").asLong(), transfer1.get("id").asLong());
        assertEquals(0, walletRepository.findById(walletId1).orElseThrow().getBalance().compareTo(new BigDecimal("400.00")));
        assertEquals(0, walletRepository.findById(walletId2).orElseThrow().getBalance().compareTo(new BigDecimal("100.00")));
        assertEquals(2, ledgerEntryRepository.count());
        assertEquals(1, transferRepository.count());

        long transferId = transfer1.get("id").asLong();
        boolean hasOutboxEvent = outboxEventRepository.findAll().stream()
                .anyMatch(event -> "TRANSFER_COMPLETED".equals(event.getEventType())
                        && String.valueOf(transferId).equals(event.getAggregateId()));

        assertTrue(hasOutboxEvent, "Outbox event TRANSFER_COMPLETED was not found");
    }

    @Test
    public void insufficientFunds() throws Exception {
        String token1 = registerAndGetToken();
        String token2 = registerAndGetToken();
        Long walletId1 = createWallet("SUR", token1);
        Long walletId2 = createWallet("SUR", token2);
        topUpWallet(walletId1, new BigDecimal("100.00"));

        TransferRequest transferRequest = new TransferRequest(walletId1, walletId2, new BigDecimal("500.00"));
        mockMvc.perform(MockMvcRequestBuilders.post("/api/transfer/execute")
                        .header("Authorization", "Bearer " + token1)
                        .header("X-Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(transferRequest)))
                .andExpect(MockMvcResultMatchers.status().isUnprocessableEntity())
                .andReturn();

        assertEquals(0, walletRepository.findById(walletId1).orElseThrow().getBalance().compareTo(new BigDecimal("100.00")));
        assertEquals(0, walletRepository.findById(walletId2).orElseThrow().getBalance().compareTo(new BigDecimal("0.00")));
        assertEquals(0, transferRepository.count());
        assertEquals(0, ledgerEntryRepository.count());
        assertEquals(0, outboxEventRepository.count());

    }

    @Test
    public void unauthorizedTransfer() throws Exception {

        String token1 = registerAndGetToken();
        String token2 = registerAndGetToken();
        Long walletId1 = createWallet("SUR", token1);
        Long walletId2 = createWallet("SUR", token2);
        topUpWallet(walletId1, new BigDecimal("1000.00"));

        TransferRequest transferRequest = new TransferRequest(walletId1, walletId2, new BigDecimal("500.00"));
        mockMvc.perform(MockMvcRequestBuilders.post("/api/transfer/execute")
                        .header("Authorization", "Bearer " + "Fake_Token")
                        .header("X-Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(transferRequest)))
                .andExpect(MockMvcResultMatchers.status().isUnauthorized())
                .andReturn();

        assertEquals(0, walletRepository.findById(walletId1).orElseThrow().getBalance().compareTo(new BigDecimal("1000.00")));
        assertEquals(0, walletRepository.findById(walletId2).orElseThrow().getBalance().compareTo(new BigDecimal("0.00")));
        assertEquals(0, transferRepository.count());
        assertEquals(0, ledgerEntryRepository.count());
        assertEquals(0, outboxEventRepository.count());

    }

    @Test
    public void transferToSelf() throws Exception {
        String token1 = registerAndGetToken();
        Long walletId1 = createWallet("SUR", token1);
        topUpWallet(walletId1, new BigDecimal("1000.00"));

        TransferRequest transferRequest = new TransferRequest(walletId1, walletId1, new BigDecimal("500.00"));
        mockMvc.perform(MockMvcRequestBuilders.post("/api/transfer/execute")
                        .header("Authorization", "Bearer " + token1)
                        .header("X-Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(transferRequest)))
                .andExpect(MockMvcResultMatchers.status().isBadRequest())
                .andReturn();

        assertEquals(0, walletRepository.findById(walletId1).orElseThrow().getBalance().compareTo(new BigDecimal("1000.00")));
        assertEquals(0, transferRepository.count());
        assertEquals(0, ledgerEntryRepository.count());
        assertEquals(0, outboxEventRepository.count());
    }

    @Test
    public void rateLimitingTest() throws Exception {
        String token1 = registerAndGetToken();
        String token2 = registerAndGetToken();
        Long walletId1 = createWallet("SUR", token1);
        Long walletId2 = createWallet("SUR", token2);
        topUpWallet(walletId1, new BigDecimal("500.00"));
        TransferRequest transferRequest1 = new TransferRequest(walletId1, walletId2, new BigDecimal("100.00"));

        for (int i = 0; i < 4; i++) {
            ResultActions actions = mockMvc.perform(MockMvcRequestBuilders.post("/api/transfer/execute")
                    .header("Authorization", "Bearer " + token1)
                    .header("X-Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(transferRequest1)));

            if (i < 3) {
                actions.andExpect(MockMvcResultMatchers.status().isOk());
            } else {
                actions.andExpect(MockMvcResultMatchers.status().isTooManyRequests())
                        .andExpect(MockMvcResultMatchers.jsonPath("$.error").exists());
            }
        }

        TransferRequest transferRequest2 = new TransferRequest(walletId2, walletId1, new BigDecimal("50.00"));
        mockMvc.perform(MockMvcRequestBuilders.post("/api/transfer/execute")
                        .header("Authorization", "Bearer " + token2)
                        .header("X-Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(transferRequest2)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        assertEquals(0, walletRepository.findById(walletId1).orElseThrow().getBalance().compareTo(new BigDecimal("250.00")));
        assertEquals(0, walletRepository.findById(walletId2).orElseThrow().getBalance().compareTo(new BigDecimal("250.00")));
        assertEquals(4, transferRepository.count());
        assertEquals(8, ledgerEntryRepository.count());
        assertEquals(4, outboxEventRepository.count());
    }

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
