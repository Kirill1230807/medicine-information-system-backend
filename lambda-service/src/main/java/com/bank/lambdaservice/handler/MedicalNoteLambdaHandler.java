package com.bank.lambdaservice.handler;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyResponseEvent;
import com.bank.lambdaservice.model.MedicalNote;
import com.bank.lambdaservice.repository.MedicalNoteRepository;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public class MedicalNoteLambdaHandler implements RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent> {

    private final MedicalNoteRepository repository;
    private final ObjectMapper objectMapper;

    public MedicalNoteLambdaHandler() {
        this.repository = new MedicalNoteRepository();
        this.objectMapper = new ObjectMapper();
    }

    @Override
    public APIGatewayProxyResponseEvent handleRequest(APIGatewayProxyRequestEvent request, Context context) {
        String method = request.getHttpMethod();
        String path = request.getPath();
        Map<String, String> pathParams = request.getPathParameters();

        context.getLogger().log("Received request: " + method + " " + path);

        try {
            String id = extractId(path, pathParams);

            return switch (method.toUpperCase()) {
                case "POST" -> handleCreate(request.getBody());
                case "GET" -> (id != null) ? handleGetById(id) : handleGetAll();
                case "DELETE" -> (id != null) ? handleDelete(id) : jsonResponse(400, Map.of("error", "ID is required for DELETE"));
                default -> jsonResponse(405, Map.of("error", "Method not allowed: " + method));
            };
        } catch (Exception e) {
            context.getLogger().log("Error processing request: " + e.getMessage());
            return jsonResponse(500, Map.of("error", "Internal server error", "details", e.getMessage()));
        }
    }

    private APIGatewayProxyResponseEvent handleCreate(String body) throws Exception {
        if (body == null || body.isBlank()) {
            return jsonResponse(400, Map.of("error", "Request body is empty"));
        }

        MedicalNote input = objectMapper.readValue(body, MedicalNote.class);
        if (input.getPatientId() == null || input.getPatientId().isBlank() ||
                input.getDiagnosis() == null || input.getDiagnosis().isBlank()) {
            return jsonResponse(400, Map.of("error", "Fields 'patientId' and 'diagnosis' are required"));
        }

        input.setId(UUID.randomUUID().toString());
        input.setCreatedAt(Instant.now().toString());

        MedicalNote saved = repository.save(input);
        return jsonResponse(201, saved);
    }

    private APIGatewayProxyResponseEvent handleGetAll() {
        List<MedicalNote> notes = repository.findAll();
        return jsonResponse(200, notes);
    }

    private APIGatewayProxyResponseEvent handleGetById(String id) {
        Optional<MedicalNote> note = repository.findById(id);
        return note.map(value -> jsonResponse(200, value))
                .orElseGet(() -> jsonResponse(404, Map.of("error", "Medical note not found", "id", id)));
    }

    private APIGatewayProxyResponseEvent handleDelete(String id) {
        boolean deleted = repository.deleteById(id);
        if (!deleted) {
            return jsonResponse(404, Map.of("error", "Medical note not found", "id", id));
        }
        return jsonResponse(200, Map.of("message", "Medical note deleted", "id", id));
    }

    private String extractId(String path, Map<String, String> pathParams) {
        if (pathParams != null && pathParams.containsKey("id") && pathParams.get("id") != null) {
            return pathParams.get("id");
        }
        if (path != null) {
            String[] segments = path.split("/");
            // Очікуємо формат /notes/{id} або /dev/notes/{id}
            for (int i = 0; i < segments.length - 1; i++) {
                if ("notes".equals(segments[i]) && !segments[i + 1].isBlank()) {
                    return segments[i + 1];
                }
            }
        }
        return null;
    }

    private APIGatewayProxyResponseEvent jsonResponse(int statusCode, Object payload) {
        try {
            return new APIGatewayProxyResponseEvent()
                    .withStatusCode(statusCode)
                    .withHeaders(Map.of("Content-Type", "application/json"))
                    .withBody(objectMapper.writeValueAsString(payload));
        } catch (Exception e) {
            return new APIGatewayProxyResponseEvent()
                    .withStatusCode(500)
                    .withHeaders(Map.of("Content-Type", "application/json"))
                    .withBody("{\"error\":\"Serialization failure\"}");
        }
    }
}