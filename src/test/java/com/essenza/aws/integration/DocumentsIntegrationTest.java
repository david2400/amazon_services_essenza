package com.essenza.aws.integration;

import com.essenza.aws.modules.amazonS3.application.output.repository.BucketAwsRepository;
import com.essenza.aws.modules.amazonS3.domain.dto.bucketaws.BucketAwsDto;
import com.essenza.aws.modules.amazonS3.domain.dto.bucketaws.CreateBucketAwsDto;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.localstack.LocalStackContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Flujo completo contra MySQL y S3 reales (LocalStack) en Docker: URLs prefirmadas, checksum,
 * deduplicación y detección de tipo. Se omite si no hay Docker. Para correr solo estas:
 * {@code ./mvnw test -Dtest=DocumentsIntegrationTest}.
 */
@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class DocumentsIntegrationTest {

    private static final String BUCKET = "essenza-it";
    private static final byte[] PDF = ("%PDF-1.4\n1 0 obj\n<< /Type /Catalog >>\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF\n")
            .getBytes(StandardCharsets.US_ASCII);

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(DockerImageName.parse("mysql:8.0"));

    @Container
    static final LocalStackContainer LOCALSTACK = new LocalStackContainer(DockerImageName.parse("localstack/localstack:3.8"))
            .withServices(LocalStackContainer.Service.S3);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "update");
        registry.add("aws.region", LOCALSTACK::getRegion);
        registry.add("aws.access-key-id", LOCALSTACK::getAccessKey);
        registry.add("aws.secret-key", LOCALSTACK::getSecretKey);
        registry.add("aws.s3.endpoint-override",
                () -> LOCALSTACK.getEndpointOverride(LocalStackContainer.Service.S3).toString());
        registry.add("aws.s3.retention.jobs-enabled", () -> "false");
    }

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private S3Client s3Client;
    @Autowired
    private BucketAwsRepository buckets;

    private static Long bucketAwsId;

    @Test
    void crearDocumentoDescargarloYDeduplicarContenidoRepetido() throws Exception {
        Long bucketId = registeredBucket();

        JsonNode first = create(bucketId, "cedula.pdf");
        assertThat(first.get("status").asText()).isEqualTo("AVAILABLE");
        assertThat(first.get("version").get("mimeType").asText()).isEqualTo("application/pdf");
        assertThat(first.has("key")).isFalse();

        // Mismo contenido, otro documento: un solo objeto físico en S3.
        create(bucketId, "copia.pdf");
        long objects = s3Client.listObjectsV2(ListObjectsV2Request.builder().bucket(BUCKET).build()).keyCount();
        assertThat(objects).isEqualTo(1);

        String url = downloadUrl(first.get("id").asText());
        HttpResponse<byte[]> download = HttpClient.newHttpClient()
                .send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(download.statusCode()).isEqualTo(200);
        assertThat(download.body()).isEqualTo(PDF);
    }

    @Test
    void cargaDirectaConUrlPrefirmadaYComplete() throws Exception {
        Long bucketId = registeredBucket();
        byte[] content = ("%PDF-1.4\n% directo " + UUID.randomUUID() + "\n%%EOF\n").getBytes(StandardCharsets.US_ASCII);
        String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));

        String initiate = objectMapper.writeValueAsString(java.util.Map.of(
                "bucketAwsId", bucketId, "fileName", "contrato.pdf", "contentType", "application/pdf",
                "sizeBytes", content.length, "sha256", sha256, "businessEntity", "CLIENTE", "businessId", "42"));
        JsonNode ticket = json(mvc.perform(post("/api/aws/v2/documents/uploads")
                        .contentType(MediaType.APPLICATION_JSON).content(initiate))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());

        HttpRequest.Builder put = HttpRequest.newBuilder(URI.create(ticket.get("url").asText()))
                .PUT(HttpRequest.BodyPublishers.ofByteArray(content));
        ticket.get("headers").fields().forEachRemaining(header -> {
            String name = header.getKey();
            if (!name.equalsIgnoreCase("content-length")) {   // lo pone el cliente HTTP
                header.getValue().forEach(value -> put.header(name, value.asText()));
            }
        });
        HttpResponse<String> upload = HttpClient.newHttpClient().send(put.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(upload.statusCode()).as(upload.body()).isEqualTo(200);

        JsonNode document = json(mvc.perform(post("/api/aws/v2/documents/uploads/" + ticket.get("uploadId").asText() + "/complete"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(document.get("status").asText()).isEqualTo("AVAILABLE");
        assertThat(document.get("businessId").asText()).isEqualTo("42");
        assertThat(document.get("version").get("sha256").asText()).isEqualTo(sha256);

        // "complete" repetido devuelve el mismo documento.
        JsonNode again = json(mvc.perform(post("/api/aws/v2/documents/uploads/" + ticket.get("uploadId").asText() + "/complete"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(again.get("id").asText()).isEqualTo(document.get("id").asText());
    }

    @Test
    void completarSinHaberSubidoResponde409() throws Exception {
        Long bucketId = registeredBucket();
        String initiate = objectMapper.writeValueAsString(java.util.Map.of(
                "bucketAwsId", bucketId, "fileName", "a.pdf", "contentType", "application/pdf",
                "sizeBytes", 10, "sha256", "a".repeat(64)));
        JsonNode ticket = json(mvc.perform(post("/api/aws/v2/documents/uploads")
                        .contentType(MediaType.APPLICATION_JSON).content(initiate))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());

        mvc.perform(post("/api/aws/v2/documents/uploads/" + ticket.get("uploadId").asText() + "/complete"))
                .andExpect(status().isConflict());
    }

    // ----------------------------------------------------------------- helpers

    private synchronized Long registeredBucket() {
        if (bucketAwsId == null) {
            s3Client.createBucket(b -> b.bucket(BUCKET));
            BucketAwsDto bucket = buckets.create(CreateBucketAwsDto.builder()
                    .projectName("integracion").applicationId(10).bucketName(BUCKET).bucketFolder("it").build());
            bucketAwsId = bucket.getId();
        }
        return bucketAwsId;
    }

    private JsonNode create(Long bucketId, String fileName) throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", fileName, "application/pdf", PDF);
        return json(mvc.perform(multipart("/api/aws/v2/documents").file(file)
                        .param("bucketAwsId", String.valueOf(bucketId))
                        .param("businessEntity", "AFILIADO")
                        .param("businessId", "123"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
    }

    private String downloadUrl(String documentId) throws Exception {
        return json(mvc.perform(post("/api/aws/v2/documents/" + documentId + "/download-url"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("url").asText();
    }

    private JsonNode json(String body) throws Exception {
        return objectMapper.readTree(body);
    }
}
