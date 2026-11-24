package com.essenza.documentos.client;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import java.util.function.Supplier;

/**
 * Cliente de la API v2 de documentos ({@code /api/aws/v2/documents}). Es seguro compartir una
 * instancia entre hilos.
 *
 * <pre>{@code
 * DocumentosClient documentos = DocumentosClient.builder()
 *         .baseUrl("http://amazon-services:8082")
 *         .token(() -> tokenService.tokenDeServicio())
 *         .build();
 *
 * Documento doc = documentos.subir(Path.of("cedula.pdf"), NuevoDocumento.en(12).tipo(3).negocio("SOLICITUD", "4711"));
 * UrlDescarga url = documentos.urlDescarga(doc.id(), Duration.ofMinutes(5));
 * }</pre>
 *
 * La subida va directo a S3 (el archivo no pasa por el servicio): se calcula el SHA-256, se pide un
 * ticket, se hace el PUT con las cabeceras firmadas y se confirma. Si el antivirus está activo el
 * documento queda en {@code PENDING_SCAN}; use {@link #esperarDisponible} si necesita esperarlo.
 */
public final class DocumentosClient {

    static final String BASE_PATH = "/api/aws/v2/documents";

    /** Cabeceras que java.net.http no deja fijar a mano (las pone él mismo). */
    private static final Set<String> RESTRICTED_HEADERS = Set.of("host", "content-length", "connection", "expect", "upgrade");

    private final URI baseUri;
    private final Supplier<String> tokenSupplier;
    private final HttpClient http;
    private final Duration requestTimeout;
    private final int completeAttempts;
    private final Duration retryDelay;
    private final ObjectMapper json;

    private DocumentosClient(Builder builder) {
        String base = Objects.requireNonNull(builder.baseUrl, "baseUrl es obligatorio").trim();
        this.baseUri = URI.create(base.endsWith("/") ? base.substring(0, base.length() - 1) : base);
        this.tokenSupplier = Objects.requireNonNull(builder.tokenSupplier, "token es obligatorio");
        this.http = builder.httpClient != null ? builder.httpClient
                : HttpClient.newBuilder().connectTimeout(builder.connectTimeout).followRedirects(HttpClient.Redirect.NORMAL).build();
        this.requestTimeout = builder.requestTimeout;
        this.completeAttempts = Math.max(1, builder.completeAttempts);
        this.retryDelay = builder.retryDelay;
        this.json = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    public static Builder builder() {
        return new Builder();
    }

    // ------------------------------------------------------------------ subir

    /** Crea un documento nuevo (versión 1) con el archivo local. */
    public Documento subir(Path archivo, NuevoDocumento datos) {
        Objects.requireNonNull(datos, "datos");
        Huella huella = huella(archivo);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("bucketAwsId", datos.bucketAwsId());
        putIfNotNull(body, "documentTypeId", datos.documentTypeId());
        putIfNotNull(body, "businessEntity", datos.businessEntity());
        putIfNotNull(body, "businessId", datos.businessId());
        if (!datos.metadata().isEmpty()) {
            body.put("metadata", datos.metadata());
        }
        putArchivo(body, archivo, huella, datos.fileName(), datos.contentType());
        return subirCon(BASE_PATH + "/uploads", body, archivo);
    }

    /** Agrega una versión nueva al documento con el archivo local. */
    public Documento nuevaVersion(String documentoId, Path archivo) {
        Huella huella = huella(archivo);
        Map<String, Object> body = new LinkedHashMap<>();
        putArchivo(body, archivo, huella, null, null);
        return subirCon(BASE_PATH + "/" + segment(documentoId) + "/uploads", body, archivo);
    }

    private Documento subirCon(String initiatePath, Map<String, Object> body, Path archivo) {
        JsonNode ticket = send(post(initiatePath, body), JsonNode.class);
        String uploadId = ticket.path("uploadId").asText(null);
        String url = ticket.path("url").asText(null);
        if (uploadId == null || url == null) {
            throw new DocumentosException(0, "Respuesta de carga inválida: falta uploadId o url", ticket.toString());
        }
        putToS3(url, ticket.path("headers"), archivo);
        return completar(uploadId);
    }

    private void putToS3(String url, JsonNode headers, Path archivo) {
        HttpRequest.Builder put = HttpRequest.newBuilder(URI.create(url)).timeout(uploadTimeout(archivo));
        headers.fields().forEachRemaining(header -> {
            if (!RESTRICTED_HEADERS.contains(header.getKey().toLowerCase(Locale.ROOT))) {
                header.getValue().forEach(value -> put.header(header.getKey(), value.asText()));
            }
        });
        try {
            put.PUT(HttpRequest.BodyPublishers.ofFile(archivo));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        HttpResponse<String> response = execute(put.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) {
            throw new DocumentosException(response.statusCode(),
                    "S3 rechazó la carga (" + response.statusCode() + ")", response.body());
        }
    }

    /** Confirma la carga. Reintenta los 409 (otra confirmación en curso, S3 aún no consistente). */
    private Documento completar(String uploadId) {
        String path = BASE_PATH + "/uploads/" + segment(uploadId) + "/complete";
        for (int attempt = 1; ; attempt++) {
            try {
                return send(post(path, null), Documento.class);
            } catch (DocumentosException e) {
                boolean retryable = e.status() == 409 || e.status() == 502 || e.status() == 503 || e.status() == 0;
                if (!retryable || attempt >= completeAttempts) {
                    throw e;
                }
                sleep(retryDelay.multipliedBy(attempt));
            }
        }
    }

    // --------------------------------------------------------------- consultar

    public Documento obtener(String documentoId) {
        return send(get(BASE_PATH + "/" + segment(documentoId)), Documento.class);
    }

    public List<VersionDocumento> versiones(String documentoId) {
        VersionDocumento[] versions = send(get(BASE_PATH + "/" + segment(documentoId) + "/versions"), VersionDocumento[].class);
        return List.of(versions);
    }

    /**
     * Documentos de un proyecto. {@code entidad}/{@code idNegocio} son opcionales (null = todos).
     * Solo devuelve documentos AVAILABLE.
     */
    public Pagina<Documento> buscar(long bucketAwsId, String entidad, String idNegocio, int pagina, int tamano) {
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("bucketAwsId", bucketAwsId);
        putIfNotNull(query, "businessEntity", entidad);
        putIfNotNull(query, "businessId", idNegocio);
        query.put("page", pagina);
        query.put("size", tamano);
        JsonNode page = send(get(BASE_PATH + queryString(query)), JsonNode.class);
        List<Documento> content = new ArrayList<>();
        for (JsonNode item : page.path("content")) {
            content.add(json.convertValue(item, Documento.class));
        }
        // Spring puede serializar Page plano o con un objeto "page" (VIA_DTO).
        JsonNode meta = page.has("page") ? page.get("page") : page;
        return new Pagina<>(content, meta.path("number").asInt(pagina), meta.path("size").asInt(tamano),
                meta.path("totalElements").asLong(content.size()), meta.path("totalPages").asInt(1));
    }

    /**
     * Espera a que el antivirus termine. Devuelve el documento AVAILABLE; lanza
     * {@link DocumentosException} si fue REJECTED o si se agota el tiempo.
     */
    public Documento esperarDisponible(String documentoId, Duration maximo) {
        Instant limite = Instant.now().plus(maximo);
        Duration pausa = Duration.ofSeconds(1);
        while (true) {
            Documento doc = obtener(documentoId);
            String versionStatus = doc.version() != null ? doc.version().status() : null;
            if (doc.disponible() && (versionStatus == null || "AVAILABLE".equals(versionStatus))) {
                return doc;
            }
            if ("REJECTED".equals(doc.status()) || "REJECTED".equals(versionStatus)) {
                throw new DocumentosException(409, "El documento " + documentoId + " fue rechazado por el antivirus", null);
            }
            if (Instant.now().plus(pausa).isAfter(limite)) {
                throw new DocumentosException(409, "El documento " + documentoId + " sigue en " + doc.status(), null);
            }
            sleep(pausa);
            pausa = pausa.multipliedBy(2).compareTo(Duration.ofSeconds(10)) > 0 ? Duration.ofSeconds(10) : pausa.multipliedBy(2);
        }
    }

    // --------------------------------------------------------------- descargar

    /** URL temporal de la versión vigente (TTL de 1 a 60 minutos). */
    public UrlDescarga urlDescarga(String documentoId, Duration vigencia) {
        return urlDescarga(documentoId, null, vigencia);
    }

    /** URL temporal de una versión concreta ({@code versionNo} null = vigente). */
    public UrlDescarga urlDescarga(String documentoId, Integer versionNo, Duration vigencia) {
        long minutes = Math.max(1, Math.min(60, vigencia.toMinutes()));
        Map<String, Object> query = new LinkedHashMap<>();
        putIfNotNull(query, "versionNo", versionNo);
        query.put("minutes", minutes);
        return send(post(BASE_PATH + "/" + segment(documentoId) + "/download-url" + queryString(query), null), UrlDescarga.class);
    }

    /**
     * Descarga la versión vigente a {@code destino} (se reemplaza si existe) y verifica su SHA-256.
     * El archivo se escribe primero en un temporal: si algo falla, {@code destino} no queda a medias.
     */
    public Path descargar(String documentoId, Path destino) {
        Documento doc = obtener(documentoId);
        UrlDescarga url = urlDescarga(documentoId, Duration.ofMinutes(5));
        Path dir = destino.toAbsolutePath().getParent();
        Path tmp = null;
        try {
            tmp = Files.createTempFile(dir, ".descarga-", ".part");
            HttpRequest request = HttpRequest.newBuilder(URI.create(url.url())).timeout(Duration.ofMinutes(30)).GET().build();
            HttpResponse<Path> response = execute(request,
                    HttpResponse.BodyHandlers.ofFile(tmp, java.nio.file.StandardOpenOption.WRITE,
                            java.nio.file.StandardOpenOption.TRUNCATE_EXISTING));
            if (response.statusCode() / 100 != 2) {
                throw new DocumentosException(response.statusCode(), "S3 rechazó la descarga (" + response.statusCode() + ")", null);
            }
            String expected = doc.version() != null ? doc.version().sha256() : null;
            if (expected != null && !expected.equalsIgnoreCase(huella(tmp).sha256())) {
                throw new DocumentosException(0, "El archivo descargado no coincide con su SHA-256", null);
            }
            Files.move(tmp, destino, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            tmp = null;
            return destino;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // temporal huérfano: no tapa el error original
                }
            }
        }
    }

    // ----------------------------------------------------------------- borrar

    /** Borrado lógico (recuperable hasta que corra la purga). Lanza 404 si no existe. */
    public Documento eliminar(String documentoId) {
        return send(withAuth(HttpRequest.newBuilder(uri(BASE_PATH + "/" + segment(documentoId)))).DELETE().build(), Documento.class);
    }

    // ---------------------------------------------------------------- helpers

    private HttpRequest get(String path) {
        return withAuth(HttpRequest.newBuilder(uri(path))).GET().build();
    }

    private HttpRequest post(String path, Object body) {
        HttpRequest.Builder builder = withAuth(HttpRequest.newBuilder(uri(path)));
        if (body == null) {
            return builder.POST(HttpRequest.BodyPublishers.noBody()).build();
        }
        try {
            return builder.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private HttpRequest.Builder withAuth(HttpRequest.Builder builder) {
        String token = tokenSupplier.get();
        if (token == null || token.isBlank()) {
            throw new DocumentosException(401, "El proveedor de token devolvió un token vacío", null);
        }
        return builder.timeout(requestTimeout)
                .header("Accept", "application/json")
                .header("Authorization", token.startsWith("Bearer ") ? token : "Bearer " + token);
    }

    private <T> T send(HttpRequest request, Class<T> type) {
        HttpResponse<byte[]> response = execute(request, HttpResponse.BodyHandlers.ofByteArray());
        String body = new String(response.body(), StandardCharsets.UTF_8);
        if (response.statusCode() / 100 != 2) {
            throw new DocumentosException(response.statusCode(), errorMessage(response.statusCode(), body), body);
        }
        try {
            return json.readValue(response.body(), type);
        } catch (IOException e) {
            throw new DocumentosException(response.statusCode(), "Respuesta no es JSON válido: " + e.getMessage(), body);
        }
    }

    private String errorMessage(int status, String body) {
        try {
            JsonNode node = json.readTree(body);
            if (node != null && node.hasNonNull("message")) {
                return node.get("message").asText();
            }
        } catch (IOException ignored) {
            // cuerpo no JSON (p. ej. un proxy): se usa el código
        }
        return "Error HTTP " + status;
    }

    private <T> HttpResponse<T> execute(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
        try {
            return http.send(request, handler);
        } catch (IOException e) {
            throw new DocumentosException("No se pudo conectar con " + request.uri().getHost() + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DocumentosException("Interrumpido", e);
        }
    }

    private URI uri(String path) {
        return URI.create(baseUri + path);
    }

    private static String segment(String value) {
        if (value == null || !value.matches("[A-Za-z0-9-]{1,64}")) {
            throw new IllegalArgumentException("Identificador inválido: " + value);
        }
        return value;
    }

    private static String queryString(Map<String, Object> params) {
        if (params.isEmpty()) {
            return "";
        }
        StringJoiner joiner = new StringJoiner("&", "?", "");
        params.forEach((key, value) -> joiner.add(key + "=" + URLEncoder.encode(String.valueOf(value), StandardCharsets.UTF_8)));
        return joiner.toString();
    }

    private static void putIfNotNull(Map<String, Object> map, String key, Object value) {
        if (value != null) {
            map.put(key, value);
        }
    }

    private static void putArchivo(Map<String, Object> body, Path archivo, Huella huella, String fileName, String contentType) {
        body.put("fileName", fileName != null ? fileName : archivo.getFileName().toString());
        body.put("contentType", contentType != null ? contentType : probeContentType(archivo));
        body.put("sizeBytes", huella.size());
        body.put("sha256", huella.sha256());
    }

    private static String probeContentType(Path archivo) {
        try {
            String probed = Files.probeContentType(archivo);
            return probed != null ? probed : "application/octet-stream";
        } catch (IOException e) {
            return "application/octet-stream";
        }
    }

    /** Tiempo de PUT proporcional al tamaño: 2 minutos + 1 minuto por cada 50 MB. */
    private static Duration uploadTimeout(Path archivo) {
        try {
            return Duration.ofMinutes(2 + Files.size(archivo) / (50L * 1024 * 1024));
        } catch (IOException e) {
            return Duration.ofMinutes(10);
        }
    }

    record Huella(long size, String sha256) {
    }

    /** Tamaño y SHA-256 leyendo el archivo por bloques (no lo carga en memoria). */
    static Huella huella(Path archivo) {
        if (archivo == null || !Files.isRegularFile(archivo)) {
            throw new IllegalArgumentException("No es un archivo: " + archivo);
        }
        try (DigestInputStream in = new DigestInputStream(Files.newInputStream(archivo), MessageDigest.getInstance("SHA-256"))) {
            byte[] buffer = new byte[64 * 1024];
            long size = 0;
            for (int read; (read = in.read(buffer)) != -1; ) {
                size += read;
            }
            byte[] digest = in.getMessageDigest().digest();
            if (size == 0) {
                throw new IllegalArgumentException("El archivo está vacío: " + archivo);
            }
            return new Huella(size, HexFormat.of().formatHex(digest));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DocumentosException("Interrumpido", e);
        }
    }

    // ---------------------------------------------------------------- builder

    public static final class Builder {
        private String baseUrl;
        private Supplier<String> tokenSupplier;
        private HttpClient httpClient;
        private Duration connectTimeout = Duration.ofSeconds(5);
        private Duration requestTimeout = Duration.ofSeconds(30);
        private int completeAttempts = 4;
        private Duration retryDelay = Duration.ofMillis(500);

        private Builder() {
        }

        /** Raíz del servicio, p. ej. {@code http://amazon-services:8082} (sin /api/aws). */
        public Builder baseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
            return this;
        }

        /** Se llama en cada petición: devuelva siempre un token vigente (con o sin "Bearer "). */
        public Builder token(Supplier<String> tokenSupplier) {
            this.tokenSupplier = tokenSupplier;
            return this;
        }

        public Builder httpClient(HttpClient httpClient) {
            this.httpClient = httpClient;
            return this;
        }

        public Builder connectTimeout(Duration connectTimeout) {
            this.connectTimeout = connectTimeout;
            return this;
        }

        public Builder requestTimeout(Duration requestTimeout) {
            this.requestTimeout = requestTimeout;
            return this;
        }

        /** Intentos de confirmación ante 409/502/503 (por defecto 4) y pausa base entre ellos. */
        public Builder reintentos(int completeAttempts, Duration retryDelay) {
            this.completeAttempts = completeAttempts;
            this.retryDelay = retryDelay;
            return this;
        }

        public DocumentosClient build() {
            return new DocumentosClient(this);
        }
    }
}
