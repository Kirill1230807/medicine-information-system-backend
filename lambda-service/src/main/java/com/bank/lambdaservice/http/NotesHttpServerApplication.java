package com.bank.lambdaservice.http;

import com.bank.lambdaservice.metrics.CloudWatchMetricsService;
import com.bank.lambdaservice.model.MedicalNote;
import com.bank.lambdaservice.repository.MedicalNoteRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class NotesHttpServerApplication {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final String INSTANCE_ID = resolveInstanceId();

    // Керовані параметри ін'єкції збоїв для експериментів (ЛР №10)
    private static final AtomicReference<Double> SIMULATED_ERROR_RATE = new AtomicReference<>(0.0);
    private static final AtomicInteger SIMULATED_DELAY_MS = new AtomicInteger(0);

    public static void main(String[] args) throws IOException {
        int port = Integer.parseInt(System.getenv().getOrDefault("SERVER_PORT", "8080"));
        MedicalNoteRepository repository = new MedicalNoteRepository();
        CloudWatchMetricsService metricsService = new CloudWatchMetricsService(INSTANCE_ID);

        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.setExecutor(Executors.newFixedThreadPool(16));

        // Healthcheck (не враховується в бізнес-метриках, щоб не спотворювати трафік)
        server.createContext("/health", exchange -> {
            try {
                repository.findAll();
                sendJson(exchange, 200, Map.of(
                        "status", "UP",
                        "instanceId", INSTANCE_ID,
                        "dynamodb", "CONNECTED",
                        "cloudwatchNamespace", CloudWatchMetricsService.NAMESPACE,
                        "simulatedErrorRate", SIMULATED_ERROR_RATE.get(),
                        "simulatedDelayMs", SIMULATED_DELAY_MS.get(),
                        "timestamp", Instant.now().toString()
                ));
            } catch (Exception e) {
                sendJson(exchange, 503, Map.of(
                        "status", "DOWN",
                        "instanceId", INSTANCE_ID,
                        "error", e.getMessage()
                ));
            }
        });

        // Інформаційний ендпоінт
        server.createContext("/info", exchange -> sendJson(exchange, 200, Map.of(
                "service", "medical-notes-http-service",
                "instanceId", INSTANCE_ID,
                "simulatedErrorRate", SIMULATED_ERROR_RATE.get(),
                "simulatedDelayMs", SIMULATED_DELAY_MS.get(),
                "timestamp", Instant.now().toString()
        )));

        // Керування симуляцією помилок та затримок: POST /simulate {"errorRate": 0.6, "delayMs": 350}
        server.createContext("/simulate", exchange -> {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJson(exchange, 405, Map.of("error", "Use POST /simulate"));
                return;
            }
            try {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Map<?, ?> payload = body.isBlank() ? Map.of() : OBJECT_MAPPER.readValue(body, Map.class);

                if (payload.containsKey("errorRate")) {
                    double rate = ((Number) payload.get("errorRate")).doubleValue();
                    SIMULATED_ERROR_RATE.set(Math.max(0.0, Math.min(1.0, rate)));
                }
                if (payload.containsKey("delayMs")) {
                    int delay = ((Number) payload.get("delayMs")).intValue();
                    SIMULATED_DELAY_MS.set(Math.max(0, delay));
                }

                sendJson(exchange, 200, Map.of(
                        "instanceId", INSTANCE_ID,
                        "simulatedErrorRate", SIMULATED_ERROR_RATE.get(),
                        "simulatedDelayMs", SIMULATED_DELAY_MS.get(),
                        "message", "Simulation parameters updated"
                ));
            } catch (Exception e) {
                sendJson(exchange, 400, Map.of("error", "Invalid simulation payload: " + e.getMessage()));
            }
        });

        // Основний CRUD ендпоінт /notes та /notes/{id} із записом метрик у CloudWatch
        server.createContext("/notes", exchange -> {
            long startNanos = System.nanoTime();
            String method = exchange.getRequestMethod().toUpperCase();
            String path = exchange.getRequestURI().getPath();
            String id = extractId(path);
            String normalizedRoute = (id != null) ? "/notes/{id}" : "/notes";

            int statusCode = 200;
            try {
                // 1. Застосування штучної затримки (якщо задано глобально або через заголовок)
                int effectiveDelay = resolveDelayMs(exchange);
                if (effectiveDelay > 0) {
                    Thread.sleep(effectiveDelay);
                }

                // 2. Перевірка штучної ін'єкції помилки 500
                if (shouldSimulateError(exchange)) {
                    statusCode = 500;
                    sendJson(exchange, 500, Map.of(
                            "instanceId", INSTANCE_ID,
                            "error", "Simulated internal server failure for CloudWatch monitoring experiment"
                    ));
                    return;
                }

                // 3. Штатна бізнес-логіка
                switch (method) {
                    case "POST" -> {
                        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                        if (body.isBlank()) {
                            statusCode = 400;
                            sendJson(exchange, 400, Map.of("instanceId", INSTANCE_ID, "error", "Request body is empty"));
                            return;
                        }
                        MedicalNote input = OBJECT_MAPPER.readValue(body, MedicalNote.class);
                        if (input.getPatientId() == null || input.getPatientId().isBlank() ||
                                input.getDiagnosis() == null || input.getDiagnosis().isBlank()) {
                            statusCode = 400;
                            sendJson(exchange, 400, Map.of("instanceId", INSTANCE_ID, "error", "Fields 'patientId' and 'diagnosis' are required"));
                            return;
                        }
                        input.setId(UUID.randomUUID().toString());
                        input.setCreatedAt(Instant.now().toString());
                        MedicalNote saved = repository.save(input);

                        statusCode = 201;
                        sendJson(exchange, 201, Map.of(
                                "instanceId", INSTANCE_ID,
                                "data", saved
                        ));
                    }
                    case "GET" -> {
                        if (id != null) {
                            Optional<MedicalNote> found = repository.findById(id);
                            if (found.isPresent()) {
                                statusCode = 200;
                                sendJson(exchange, 200, Map.of(
                                        "instanceId", INSTANCE_ID,
                                        "data", found.get()
                                ));
                            } else {
                                statusCode = 404;
                                sendJson(exchange, 404, Map.of(
                                        "instanceId", INSTANCE_ID,
                                        "error", "Medical note not found",
                                        "id", id
                                ));
                            }
                        } else {
                            List<MedicalNote> notes = repository.findAll();
                            statusCode = 200;
                            sendJson(exchange, 200, Map.of(
                                    "instanceId", INSTANCE_ID,
                                    "count", notes.size(),
                                    "data", notes
                            ));
                        }
                    }
                    case "DELETE" -> {
                        if (id == null) {
                            statusCode = 400;
                            sendJson(exchange, 400, Map.of("instanceId", INSTANCE_ID, "error", "ID is required for DELETE"));
                            return;
                        }
                        boolean deleted = repository.deleteById(id);
                        if (!deleted) {
                            statusCode = 404;
                            sendJson(exchange, 404, Map.of("instanceId", INSTANCE_ID, "error", "Medical note not found", "id", id));
                        } else {
                            statusCode = 200;
                            sendJson(exchange, 200, Map.of("instanceId", INSTANCE_ID, "message", "Medical note deleted", "id", id));
                        }
                    }
                    default -> {
                        statusCode = 405;
                        sendJson(exchange, 405, Map.of("instanceId", INSTANCE_ID, "error", "Method not allowed: " + method));
                    }
                }
            } catch (Exception e) {
                statusCode = 500;
                sendJson(exchange, 500, Map.of(
                        "instanceId", INSTANCE_ID,
                        "error", "Internal server error",
                        "details", String.valueOf(e.getMessage())
                ));
            } finally {
                double latencyMs = (System.nanoTime() - startNanos) / 1_000_000.0;
                metricsService.recordHttpRequest(method, normalizedRoute, statusCode, latencyMs);
            }
        });

        server.start();
        System.out.println("NotesHttpServerApplication [" + INSTANCE_ID + "] started on port " + port +
                " with CloudWatch namespace " + CloudWatchMetricsService.NAMESPACE);
    }

    private static int resolveDelayMs(HttpExchange exchange) {
        String headerDelay = exchange.getRequestHeaders().getFirst("X-Simulate-Delay");
        if (headerDelay != null) {
            try {
                return Math.max(0, Integer.parseInt(headerDelay.trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        return SIMULATED_DELAY_MS.get();
    }

    private static boolean shouldSimulateError(HttpExchange exchange) {
        String headerError = exchange.getRequestHeaders().getFirst("X-Simulate-Error");
        if ("true".equalsIgnoreCase(headerError)) {
            return true;
        }
        double rate = SIMULATED_ERROR_RATE.get();
        return rate > 0.0 && ThreadLocalRandom.current().nextDouble() < rate;
    }

    private static String resolveInstanceId() {
        String envId = System.getenv("INSTANCE_ID");
        if (envId != null && !envId.isBlank()) {
            return envId;
        }
        String hostname = System.getenv("HOSTNAME");
        return (hostname != null && !hostname.isBlank()) ? hostname : "local-instance";
    }

    private static String extractId(String path) {
        if (path == null) return null;
        String[] segments = path.split("/");
        for (int i = 0; i < segments.length - 1; i++) {
            if ("notes".equals(segments[i]) && !segments[i + 1].isBlank()) {
                return segments[i + 1];
            }
        }
        return null;
    }

    private static void sendJson(HttpExchange exchange, int statusCode, Object payload) throws IOException {
        byte[] bytes = OBJECT_MAPPER.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.getResponseHeaders().set("X-Instance-Id", INSTANCE_ID);
        exchange.sendResponseHeaders(statusCode, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}