package com.bank.lambdaservice.http;

import com.bank.lambdaservice.model.MedicalNote;
import com.bank.lambdaservice.repository.MedicalNoteRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.Executors;

public class NotesHttpServerApplication {

    private static final ObjectMapper objectMapper = new ObjectMapper();
    private static MedicalNoteRepository repository;
    private static String instanceId;

    public static void main(String[] args) throws IOException {
        int port = Integer.parseInt(System.getenv().getOrDefault("SERVER_PORT", "8080"));
        instanceId = resolveInstanceId();
        repository = new MedicalNoteRepository();

        // Пробуємо ініціалізувати таблицю в LocalStack при старті (з повторами, якщо LocalStack ще вантажиться)
        initDynamoDbWithRetry();

        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());

        server.createContext("/health", NotesHttpServerApplication::handleHealth);
        server.createContext("/notes", NotesHttpServerApplication::handleNotes);
        server.createContext("/", NotesHttpServerApplication::handleRoot);

        server.start();
        System.out.printf("[%s] Notes HTTP Server started on port %d (Instance ID: %s)%n",
                Instant.now(), port, instanceId);
    }

    private static String resolveInstanceId() {
        String envId = System.getenv("INSTANCE_ID");
        if (envId != null && !envId.isBlank()) {
            return envId;
        }
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "instance-" + UUID.randomUUID().toString().substring(0, 8);
        }
    }

    private static void initDynamoDbWithRetry() {
        for (int attempt = 1; attempt <= 10; attempt++) {
            try {
                repository.ensureTableExists();
                System.out.printf("[%s] Connected to DynamoDB successfully.%n", instanceId);
                return;
            } catch (Exception e) {
                System.out.printf("[%s] Waiting for LocalStack DynamoDB (attempt %d/10): %s%n",
                        instanceId, attempt, e.getMessage());
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private static void handleRoot(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (!"/".equals(path) && !"/info".equals(path)) {
            sendJson(exchange, 404, Map.of(
                    "error", "Not Found",
                    "path", path,
                    "instanceId", instanceId
            ));
            return;
        }
        sendJson(exchange, 200, Map.of(
                "service", "medicine-notes-service",
                "instanceId", instanceId,
                "timestamp", Instant.now().toString()
        ));
    }

    private static void handleHealth(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, Map.of("error", "Method Not Allowed", "instanceId", instanceId));
            return;
        }
        boolean dbHealthy = repository.isHealthy();
        int statusCode = dbHealthy ? 200 : 503;
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("status", dbHealthy ? "UP" : "DOWN");
        response.put("instanceId", instanceId);
        response.put("dynamodb", dbHealthy ? "CONNECTED" : "UNAVAILABLE");
        response.put("timestamp", Instant.now().toString());

        sendJson(exchange, statusCode, response);
    }

    private static void handleNotes(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod().toUpperCase();
        String path = exchange.getRequestURI().getPath();
        String id = extractId(path);

        System.out.printf("[%s] %s %s%n", instanceId, method, path);

        try {
            switch (method) {
                case "POST" -> {
                    String body = readBody(exchange);
                    if (body == null || body.isBlank()) {
                        sendJson(exchange, 400, Map.of("error", "Request body is empty", "instanceId", instanceId));
                        return;
                    }
                    MedicalNote input = objectMapper.readValue(body, MedicalNote.class);
                    if (input.getPatientId() == null || input.getPatientId().isBlank() ||
                            input.getDiagnosis() == null || input.getDiagnosis().isBlank()) {
                        sendJson(exchange, 400, Map.of("error", "Fields 'patientId' and 'diagnosis' are required", "instanceId", instanceId));
                        return;
                    }
                    input.setId(UUID.randomUUID().toString());
                    input.setCreatedAt(Instant.now().toString());
                    MedicalNote saved = repository.save(input);

                    Map<String, Object> res = new LinkedHashMap<>();
                    res.put("instanceId", instanceId);
                    res.put("data", saved);
                    sendJson(exchange, 201, res);
                }
                case "GET" -> {
                    if (id != null) {
                        Optional<MedicalNote> note = repository.findById(id);
                        if (note.isPresent()) {
                            Map<String, Object> res = new LinkedHashMap<>();
                            res.put("instanceId", instanceId);
                            res.put("data", note.get());
                            sendJson(exchange, 200, res);
                        } else {
                            sendJson(exchange, 404, Map.of("error", "Medical note not found", "id", id, "instanceId", instanceId));
                        }
                    } else {
                        List<MedicalNote> notes = repository.findAll();
                        Map<String, Object> res = new LinkedHashMap<>();
                        res.put("instanceId", instanceId);
                        res.put("count", notes.size());
                        res.put("items", notes);
                        sendJson(exchange, 200, res);
                    }
                }
                case "DELETE" -> {
                    if (id == null) {
                        sendJson(exchange, 400, Map.of("error", "ID is required for DELETE", "instanceId", instanceId));
                        return;
                    }
                    boolean deleted = repository.deleteById(id);
                    if (!deleted) {
                        sendJson(exchange, 404, Map.of("error", "Medical note not found", "id", id, "instanceId", instanceId));
                    } else {
                        sendJson(exchange, 200, Map.of("message", "Medical note deleted", "id", id, "instanceId", instanceId));
                    }
                }
                default -> sendJson(exchange, 405, Map.of("error", "Method not allowed: " + method, "instanceId", instanceId));
            }
        } catch (Exception e) {
            e.printStackTrace();
            sendJson(exchange, 500, Map.of("error", "Internal server error", "details", String.valueOf(e.getMessage()), "instanceId", instanceId));
        }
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

    private static String readBody(HttpExchange exchange) throws IOException {
        try (InputStream is = exchange.getRequestBody()) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void sendJson(HttpExchange exchange, int statusCode, Object payload) throws IOException {
        byte[] bytes = objectMapper.writeValueAsBytes(payload);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.getResponseHeaders().set("X-Instance-Id", instanceId);
        exchange.sendResponseHeaders(statusCode, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}