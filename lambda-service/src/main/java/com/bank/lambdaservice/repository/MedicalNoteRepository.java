package com.bank.lambdaservice.repository;

import com.bank.lambdaservice.model.MedicalNote;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

import java.net.URI;
import java.util.*;

public class MedicalNoteRepository {

    private final DynamoDbClient dynamoDb;
    private final String tableName;

    public MedicalNoteRepository() {
        this.tableName = System.getenv().getOrDefault("TABLE_NAME", "MedicalNotes");
        String endpoint = resolveEndpoint();

        this.dynamoDb = DynamoDbClient.builder()
                .endpointOverride(URI.create(endpoint))
                .region(Region.of(System.getenv().getOrDefault("AWS_REGION", "us-east-1")))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create("test", "test")))
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .build();
    }

    private String resolveEndpoint() {
        String customEndpoint = System.getenv("AWS_ENDPOINT_URL");
        if (customEndpoint != null && !customEndpoint.isBlank()) {
            return customEndpoint;
        }
        String localstackHost = System.getenv("LOCALSTACK_HOSTNAME");
        if (localstackHost != null && !localstackHost.isBlank()) {
            return "http://" + localstackHost + ":4566";
        }
        return "http://host.docker.internal:4566";
    }

    public MedicalNote save(MedicalNote note) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("id", AttributeValue.fromS(note.getId()));
        item.put("patientId", AttributeValue.fromS(note.getPatientId() != null ? note.getPatientId() : ""));
        item.put("doctorName", AttributeValue.fromS(note.getDoctorName() != null ? note.getDoctorName() : ""));
        item.put("diagnosis", AttributeValue.fromS(note.getDiagnosis() != null ? note.getDiagnosis() : ""));
        item.put("note", AttributeValue.fromS(note.getNote() != null ? note.getNote() : ""));
        item.put("createdAt", AttributeValue.fromS(note.getCreatedAt()));

        dynamoDb.putItem(PutItemRequest.builder()
                .tableName(tableName)
                .item(item)
                .build());
        return note;
    }

    public Optional<MedicalNote> findById(String id) {
        GetItemResponse response = dynamoDb.getItem(GetItemRequest.builder()
                .tableName(tableName)
                .key(Map.of("id", AttributeValue.fromS(id)))
                .build());

        if (!response.hasItem() || response.item().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(mapToNote(response.item()));
    }

    public List<MedicalNote> findAll() {
        ScanResponse response = dynamoDb.scan(ScanRequest.builder()
                .tableName(tableName)
                .build());

        List<MedicalNote> notes = new ArrayList<>();
        for (Map<String, AttributeValue> item : response.items()) {
            notes.add(mapToNote(item));
        }
        return notes;
    }

    public boolean deleteById(String id) {
        DeleteItemResponse response = dynamoDb.deleteItem(DeleteItemRequest.builder()
                .tableName(tableName)
                .key(Map.of("id", AttributeValue.fromS(id)))
                .returnValues(ReturnValue.ALL_OLD)
                .build());
        return response.hasAttributes() && !response.attributes().isEmpty();
    }

    private MedicalNote mapToNote(Map<String, AttributeValue> item) {
        return new MedicalNote(
                item.containsKey("id") ? item.get("id").s() : null,
                item.containsKey("patientId") ? item.get("patientId").s() : null,
                item.containsKey("doctorName") ? item.get("doctorName").s() : null,
                item.containsKey("diagnosis") ? item.get("diagnosis").s() : null,
                item.containsKey("note") ? item.get("note").s() : null,
                item.containsKey("createdAt") ? item.get("createdAt").s() : null
        );
    }
}