# essenza-documentos-client

Cliente Java (17+) de la API v2 de documentos de `amazon_services_essenza`. Sube directo a S3
(el archivo no pasa por el servicio), calcula y verifica el SHA-256 y traduce los errores.

## Instalar

```bash
cd clients/essenza-documentos-client
mvn install
```

```xml
<dependency>
    <groupId>com.essenza</groupId>
    <artifactId>essenza-documentos-client</artifactId>
    <version>1.0.0</version>
</dependency>
```

## Uso

```java
DocumentosClient documentos = DocumentosClient.builder()
        .baseUrl("http://amazon-services:8082")        // sin /api/aws
        .token(() -> tokenService.tokenVigente())       // se llama en cada petición
        .build();                                        // una instancia para toda la app

// Subir (versión 1)
Documento doc = documentos.subir(Path.of("cedula.pdf"),
        NuevoDocumento.en(12).tipo(3).negocio("SOLICITUD", "4711").metadato("origen", "portal"));
// Con antivirus activo queda PENDING_SCAN; si necesita esperarlo:
doc = documentos.esperarDisponible(doc.id(), Duration.ofMinutes(2));

// Nueva versión
documentos.nuevaVersion(doc.id(), Path.of("cedula-v2.pdf"));

// Descargar: URL temporal para el navegador, o al disco (verifica el SHA-256)
UrlDescarga url = documentos.urlDescarga(doc.id(), Duration.ofMinutes(5));
documentos.descargar(doc.id(), Path.of("/tmp/cedula.pdf"));

// Buscar los documentos de una solicitud
Pagina<Documento> pagina = documentos.buscar(12, "SOLICITUD", "4711", 0, 20);

// Imágenes de correo: tipo documental PUBLIC -> URL permanente para el HTML
String src = documentos.subir(Path.of("logo.png"), NuevoDocumento.en(12).tipo(9)).version().publicUrl();

// Borrado lógico
documentos.eliminar(doc.id());
```

## Errores

Todo error es `DocumentosException` con `status()`: 400 datos inválidos, 401/403 token, 404 no existe
o no es de su aplicativo, 409 aún no listo (antivirus) o conflicto, 502 falla de AWS, 0 sin conexión.
La confirmación de la carga reintenta sola los 409/502/503 (`reintentos(4, 500ms)` por defecto).

## Guarde el `id`, no la URL

Las URLs de descarga caducan en minutos. En su base de datos guarde `doc.id()` y pida una URL
cuando la necesite. La única excepción son las `publicUrl` de documentos públicos.
