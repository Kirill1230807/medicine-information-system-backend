package com.bank.lambdaservice.metrics;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.cloudwatch.model.Dimension;
import software.amazon.awssdk.services.cloudwatch.model.MetricDatum;
import software.amazon.awssdk.services.cloudwatch.model.PutMetricDataRequest;
import software.amazon.awssdk.services.cloudwatch.model.StandardUnit;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class CloudWatchMetricsService {

    public static final String NAMESPACE = "MedicineSystem/NotesService";

    private final CloudWatchClient cloudWatchClient;
    private final String instanceId;
    private final ExecutorService publisherExecutor;

    public CloudWatchMetricsService(String instanceId) {
        // Вимикаємо бінарний CBOR протокол для повної сумісності з LocalStack 3.8.1
        System.setProperty("aws.cborEnabled", "false");

        this.instanceId = instanceId;
        String endpoint = resolveEndpoint();
        String region = System.getenv().getOrDefault("AWS_REGION", "us-east-1");

        this.cloudWatchClient = CloudWatchClient.builder()
                .endpointOverride(URI.create(endpoint))
                .region(Region.of(region))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create("test", "test")))
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .build();

        this.publisherExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "cw-metrics-publisher");
            t.setDaemon(true);
            return t;
        });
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
        return "http://localhost:4566";
    }

    public void recordHttpRequest(String method, String route, int statusCode, double latencyMs) {
        boolean isError = statusCode >= 400;
        Instant now = Instant.now();

        publisherExecutor.submit(() -> {
            try {
                Dimension serviceDim = Dimension.builder()
                        .name("Service")
                        .value("notes-service")
                        .build();

                Dimension instanceDim = Dimension.builder()
                        .name("InstanceId")
                        .value(instanceId)
                        .build();

                Dimension routeDim = Dimension.builder()
                        .name("Endpoint")
                        .value(method + " " + route)
                        .build();

                List<Dimension> serviceDims = List.of(serviceDim);
                List<Dimension> detailedDims = List.of(serviceDim, instanceDim, routeDim);

                MetricDatum requestCountService = MetricDatum.builder()
                        .metricName("RequestCount")
                        .unit(StandardUnit.COUNT)
                        .value(1.0)
                        .timestamp(now)
                        .dimensions(serviceDims)
                        .build();

                MetricDatum errorCountService = MetricDatum.builder()
                        .metricName("ErrorCount")
                        .unit(StandardUnit.COUNT)
                        .value(isError ? 1.0 : 0.0)
                        .timestamp(now)
                        .dimensions(serviceDims)
                        .build();

                MetricDatum latencyService = MetricDatum.builder()
                        .metricName("ResponseLatency")
                        .unit(StandardUnit.MILLISECONDS)
                        .value(latencyMs)
                        .timestamp(now)
                        .dimensions(serviceDims)
                        .build();

                MetricDatum requestCountDetailed = MetricDatum.builder()
                        .metricName("RequestCount")
                        .unit(StandardUnit.COUNT)
                        .value(1.0)
                        .timestamp(now)
                        .dimensions(detailedDims)
                        .build();

                MetricDatum errorCountDetailed = MetricDatum.builder()
                        .metricName("ErrorCount")
                        .unit(StandardUnit.COUNT)
                        .value(isError ? 1.0 : 0.0)
                        .timestamp(now)
                        .dimensions(detailedDims)
                        .build();

                MetricDatum latencyDetailed = MetricDatum.builder()
                        .metricName("ResponseLatency")
                        .unit(StandardUnit.MILLISECONDS)
                        .value(latencyMs)
                        .timestamp(now)
                        .dimensions(detailedDims)
                        .build();

                PutMetricDataRequest request = PutMetricDataRequest.builder()
                        .namespace(NAMESPACE)
                        .metricData(
                                requestCountService,
                                errorCountService,
                                latencyService,
                                requestCountDetailed,
                                errorCountDetailed,
                                latencyDetailed
                        )
                        .build();

                cloudWatchClient.putMetricData(request);
            } catch (Exception e) {
                System.err.println("[" + instanceId + "] Failed to publish CloudWatch metrics: " + e.getMessage());
            }
        });
    }
}