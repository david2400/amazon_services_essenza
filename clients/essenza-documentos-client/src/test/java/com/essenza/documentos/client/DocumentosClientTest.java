package com.essenza.documentos.client;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Simula el servicio y S3 con el HttpServer del JDK. */
class DocumentosClientTest {

    private static final String HOLA_SHA = "0b894166d3336435c800bea36ff21b29eaa801a52f584c006c49289a0dcf6e2f"; // "hola mundo"

    @TempDir
    Path dir;

    private HttpServer server;
    private String base;
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final Map<String, byte[]> s3 = new ConcurrentHashMap<>();
    private final AtomicInteger completeConflicts = new AtomicInteger();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void handle(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        String path = ex.getRequestURI().getPath();
        byte[] body = ex.getRequestBody().readAllBytes();
        calls.add(method + " " + ex.getRequestURI());
        if (path.startsWith("/s3/")) {
            if (method.equals("PUT")) {
                if (!HOLA_SHA.equals(ex.getRequestHeaders().getFirst("x-amz-meta-sha"))) {
                    reply(ex, 403, "<Error>SignatureDoesNotMatch</Error>");
                    return;
                }
                s3.put(path, body);
                reply(ex, 200, "");
            } else {
                byte[] content = s3.get(path);
                ex.sendResponseHeaders(200, content.length);
                ex.getResponseBody().write(content);
                ex.close();
            }
            return;
        }
        if (!"Bearer t0k3n".equals(ex.getRequestHeaders().getFirst("Authorization"))) {
            reply(ex, 401, "{\"status\":401,\"message\":\"token inválido\"}");
            return;
        }
        String request = new String(body, StandardCharsets.UTF_8);
        switch (method + " " + path) {
            case "POST /api/aws/v2/documents/uploads" -> {
                assertTrue(request.contains("\"sha256\":\"" + HOLA_SHA + "\""), request);
                assertTrue(request.contains("\"sizeBytes\":10"), request);
                assertTrue(request.contains("\"businessId\":\"4711\""), request);
                reply(ex, 201, "{\"uploadId\":\"up-1\",\"method\":\"PUT\",\"url\":\"" + base + "/s3/k/hola.txt\","
                        + "\"headers\":{\"host\":[\"s3\"],\"x-amz-meta-sha\":[\"" + HOLA_SHA + "\"]}}");
            }
            case "POST /api/aws/v2/documents/uploads/up-1/complete" -> {
                if (completeConflicts.getAndDecrement() > 0) {
                    reply(ex, 409, "{\"status\":409,\"message\":\"en proceso\"}");
                } else {
                    reply(ex, 200, documento("AVAILABLE"));
                }
            }
            case "GET /api/aws/v2/documents/doc-1" -> reply(ex, 200, documento("AVAILABLE"));
            case "POST /api/aws/v2/documents/doc-1/download-url" ->
                    reply(ex, 200, "{\"url\":\"" + base + "/s3/k/hola.txt\",\"fileName\":\"hola.txt\",\"versionNo\":1}");
            case "GET /api/aws/v2/documents" -> reply(ex, 200,
                    "{\"content\":[" + documento("AVAILABLE") + "],\"page\":{\"size\":20,\"number\":0,\"totalElements\":41,\"totalPages\":3}}");
            default -> reply(ex, 404, "{\"status\":404,\"message\":\"Documento no existe\"}");
        }
    }

    private static String documento(String status) {
        return "{\"id\":\"doc-1\",\"bucketAwsId\":12,\"status\":\"" + status + "\",\"currentVersion\":1,"
                + "\"version\":{\"versionNo\":1,\"sha256\":\"" + HOLA_SHA + "\",\"status\":\"" + status + "\"},"
                + "\"createdAt\":\"2026-11-20T10:00:00Z\",\"campoNuevo\":true}";
    }

    private static void reply(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            ex.getResponseBody().write(bytes);
        }
        ex.close();
    }

    private DocumentosClient client(String token) {
        return DocumentosClient.builder().baseUrl(base + "/").token(() -> token)
                .reintentos(3, Duration.ofMillis(10)).build();
    }

    private Path hola() throws IOException {
        return Files.writeString(dir.resolve("hola.txt"), "hola mundo");
    }

    @Test
    void subeDirectoAS3ConLasCabecerasFirmadasYConfirma() throws IOException {
        completeConflicts.set(1);

        Documento doc = client("t0k3n").subir(hola(), NuevoDocumento.en(12).negocio("SOLICITUD", "4711"));

        assertEquals("doc-1", doc.id());
        assertTrue(doc.disponible());
        assertArrayEquals("hola mundo".getBytes(StandardCharsets.UTF_8), s3.get("/s3/k/hola.txt"));
        assertEquals(List.of("POST /api/aws/v2/documents/uploads", "PUT /s3/k/hola.txt",
                "POST /api/aws/v2/documents/uploads/up-1/complete", "POST /api/aws/v2/documents/uploads/up-1/complete"), calls);
    }

    @Test
    void descargaYVerificaElSha256() throws IOException {
        s3.put("/s3/k/hola.txt", "hola mundo".getBytes(StandardCharsets.UTF_8));

        Path destino = client("t0k3n").descargar("doc-1", dir.resolve("copia.txt"));

        assertEquals("hola mundo", Files.readString(destino));
    }

    @Test
    void descargaCorruptaNoDejaElArchivoDestino() {
        s3.put("/s3/k/hola.txt", "otra cosa".getBytes(StandardCharsets.UTF_8));

        assertThrows(DocumentosException.class, () -> client("t0k3n").descargar("doc-1", dir.resolve("copia.txt")));
        assertTrue(Files.notExists(dir.resolve("copia.txt")));
    }

    @Test
    void buscarLeeLaPaginaEnFormatoViaDto() {
        Pagina<Documento> page = client("t0k3n").buscar(12, "SOLICITUD", null, 0, 20);

        assertEquals(1, page.contenido().size());
        assertEquals(41, page.totalElementos());
        assertTrue(page.hayMas());
        assertTrue(calls.get(0).contains("bucketAwsId=12&businessEntity=SOLICITUD&page=0&size=20"), calls.get(0));
    }

    @Test
    void erroresTraenCodigoYMensajeDelServicio() {
        DocumentosException notFound = assertThrows(DocumentosException.class, () -> client("t0k3n").obtener("no-existe"));
        assertTrue(notFound.isNotFound());
        assertEquals("Documento no existe", notFound.getMessage());

        DocumentosException unauthorized = assertThrows(DocumentosException.class, () -> client("malo").obtener("doc-1"));
        assertEquals(401, unauthorized.status());
    }

    @Test
    void rechazaIdentificadoresQueRomperianLaRuta() {
        assertThrows(IllegalArgumentException.class, () -> client("t0k3n").obtener("../files-amazon"));
    }
}
