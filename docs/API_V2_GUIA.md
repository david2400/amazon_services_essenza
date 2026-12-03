# Guía para aplicativos consumidores: API v2 de documentos

Base: `https://<host>/api/aws/v2/documents`. Todas las llamadas llevan `Authorization: Bearer <token de access_control>`.

## La regla principal

Tu aplicativo guarda **solo el `id` del documento** (UUID) junto a su registro de negocio. Nunca bucket,
clave ni URL de S3: el nombre, el tamaño, el tipo, las versiones y la URL de descarga se piden al servicio.

| Antes (v1) | Ahora (v2) |
| --- | --- |
| Envías `bucket`, `carpeta`, `bucket_aws_id` | Envías `bucketAwsId` (tu proyecto) y, si aplica, `documentTypeId` |
| Guardas `key` y `s3Url` | Guardas `id` |
| Reemplazar pisa el archivo | Cada cambio es una versión nueva; las anteriores se conservan |
| Descargas por `bucket` + `clave` | Pides una URL temporal por `id` |
| Borrar es inmediato | Borrar es lógico; la purga física llega a los 30 días |

## 1. Subir un archivo pequeño (hasta el límite del servicio, 10 MB por defecto)

```bash
curl -X POST "$BASE" -H "Authorization: Bearer $TOKEN" \
  -F file=@cedula.pdf -F bucketAwsId=7 -F documentTypeId=3 \
  -F businessEntity=AFILIADO -F businessId=123 \
  -F 'metadata={"origen":"portal"}'
```

Respuesta `201`: el documento con `id`, `status` y la versión 1 (`mimeType` es el tipo **real** detectado
por el contenido, no el que declaraste).

## 2. Subir un archivo grande o desde el navegador (carga directa a S3)

```bash
# 1) Pedir la URL (declaras nombre, tipo, tamaño y SHA-256 en hexadecimal)
curl -X POST "$BASE/uploads" -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{
  "bucketAwsId": 7, "documentTypeId": 3, "businessEntity": "AFILIADO", "businessId": "123",
  "fileName": "contrato.pdf", "contentType": "application/pdf",
  "sizeBytes": 2483112, "sha256": "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"
}'
# → { "uploadId": "...", "method": "PUT", "url": "https://...", "headers": { ... }, "expiresAt": "..." }

# 2) Subir el archivo a S3 con EXACTAMENTE esas cabeceras (forman parte de la firma)
curl -X PUT "$URL" -H "content-type: application/pdf" -H "x-amz-checksum-sha256: ..." --data-binary @contrato.pdf

# 3) Confirmar
curl -X POST "$BASE/uploads/$UPLOAD_ID/complete" -H "Authorization: Bearer $TOKEN"
```

- La URL vence en 15 minutos.
- Si `complete` responde **409**, el archivo aún no llegó a S3: reintenta en unos segundos.
- Si responde **400**, el archivo no cumple (tamaño o SHA-256 distintos, tipo no permitido): la carga se
  descarta y hay que iniciar otra.
- `complete` es idempotente: repetirlo devuelve el mismo documento.

### Archivos grandes (100 MB o más): carga por partes

Desde 100 MB (y hasta 50 GB por defecto) el ticket no trae `url` sino `multipart`:

```json
{ "uploadId": "...", "url": null, "expiresAt": "...",
  "multipart": { "partSizeBytes": 67108864, "partCount": 4,
                 "parts": [ { "partNumber": 1, "url": "https://..." }, ... ] } }
```

1. Corta el archivo en trozos de `partSizeBytes` (el último puede ser menor) y haz `PUT` de cada trozo a la URL
   de su parte, sin cabeceras extra. Puedes subir varias a la vez y reintentar una parte que falle.
2. Guarda el `ETag` de la respuesta de cada parte (desde el navegador, el bucket ya expone `ETag` por CORS).
3. Confirma enviando las partes:
   `POST $BASE/uploads/$UPLOAD_ID/complete` con `{"parts":[{"partNumber":1,"eTag":"\"abc...\""}, ...]}`.

- Las URLs de las partes duran 6 horas.
- Si faltan partes o un `eTag` no corresponde, `complete` responde **400** y la carga **sigue viva**: corrige y
  repite (no hay que volver a subir).
- Al confirmar, el servicio lee el archivo entero para verificar el SHA-256 (≈ 30–60 s por cada 5 GB). Si tu
  conexión se corta antes, repite `complete`: responde 409 mientras verifica y luego el documento.
- Con el antivirus activo, revisa el tamaño máximo que GuardDuty escanea: un archivo más grande se quedaría sin
  resultado y se rechazaría al vencer el tiempo del antivirus.

## 3. Versiones

```bash
curl -X POST "$BASE/$ID/versions" -H "Authorization: Bearer $TOKEN" -F file=@cedula-v2.pdf   # pequeño
curl -X POST "$BASE/$ID/uploads"  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{...}'  # grande
curl "$BASE/$ID/versions" -H "Authorization: Bearer $TOKEN"                                   # historial
```

## 4. Consultar y descargar

```bash
curl "$BASE/$ID" -H "Authorization: Bearer $TOKEN"
curl "$BASE?bucketAwsId=7&businessEntity=AFILIADO&businessId=123" -H "Authorization: Bearer $TOKEN"
curl -X POST "$BASE/$ID/download-url?minutes=5" -H "Authorization: Bearer $TOKEN"   # { url, fileName, expiresAt }
curl "$BASE/$ID/content" -H "Authorization: Bearer $TOKEN" -o archivo.pdf           # si no puedes usar la URL
```

- Pide la URL justo antes de usarla y no la guardes: vence.
- Con antivirus activo, una versión recién subida responde **409** hasta que termina el análisis.
- Un documento de otro aplicativo responde **404**, igual que uno inexistente.

## 5. Borrar y retención legal

```bash
curl -X DELETE "$BASE/$ID" -H "Authorization: Bearer $TOKEN"
curl -X PUT "$BASE/$ID/legal-hold?enabled=true" -H "Authorization: Bearer $TOKEN"
```

El borrado es lógico: el documento deja de aparecer y de descargarse, y su contenido se borra
físicamente a los 30 días, salvo que tenga retención legal.

## 6. Eventos (opcional): enterarte sin consultar

Suscribe una cola SQS o un endpoint HTTPS al tópico SNS de documentos con un filtro por tu aplicativo:

```json
{ "applicationId": ["10"], "eventType": ["DocumentAvailable", "DocumentRejected"] }
```

| Evento | Cuándo |
| --- | --- |
| `DocumentAvailable` | Una versión quedó lista para descargar |
| `DocumentRejected` | El antivirus rechazó una versión (`reason`: `malware` o `scan-timeout`) |
| `DocumentDeleted` | Se borró (lógicamente) un documento |
| `DocumentPurged` | Se borró físicamente su contenido |

Cuerpo del mensaje: `{ type, documentId, bucketAwsId, applicationId, businessEntity, businessId, versionNo, reason, occurredAt, requestId }`.
La entrega es **al menos una vez**: descarta duplicados con el atributo `eventId`. El evento se registra en la
misma transacción que el cambio, así que todo documento creado, borrado o resuelto por el antivirus tiene su
evento: nunca uno sin el otro.

## 7. Errores

| Código | Significado | Qué hacer |
| --- | --- | --- |
| 400 | Datos o archivo inválidos (tipo no permitido, tamaño, metadata) | Corregir y reenviar |
| 401 | Sin token o token inválido | Renovar el token |
| 404 | No existe o no es de tu aplicativo | Revisar el `id` y el `bucketAwsId` |
| 409 | Aún en proceso (carga sin terminar, antivirus) | Reintentar en unos segundos |
| 429 | Superaste el límite de peticiones de tu aplicativo | Esperar los segundos de `Retry-After` |
| 502 | Falla de AWS | Reintentar con espera |

Toda respuesta trae la cabecera `X-Request-Id`. Puedes enviar la tuya (8 a 64 caracteres: letras, dígitos,
`. _ : -`), por ejemplo el id de la petición que está atendiendo tu aplicativo; si no, el servicio genera una.
Al reportar un problema incluye ese id: con él se encuentra la petición en los logs del servicio. Los eventos
SNS que cause esa petición llevan el mismo valor en el atributo y el campo `requestId`.

## 8. Migrar tus archivos v1 (y el retiro de la v1)

El equipo del servicio ejecuta `POST /v2/documents/migrations/v1?bucketAwsId=<tu proyecto>&businessEntity=<entidad>`
por lotes. Cada archivo v1 pasa a ser un documento v2 (el `reference` queda como `businessId` y el id v1 en
`metadata.v1FileId`). La v1 sigue funcionando mientras migras: los dos comparten el mismo archivo físico sin
depender uno del otro.

Durante la transición el servicio mide quién sigue usando la v1 (métrica `s3.v1.requests{caller,operation}` y
log `[v1-uso]`). Cuando se anuncie la fecha de retiro, las respuestas v1 traerán las cabeceras `Deprecation`,
`Sunset` (fecha de apagado) y `Link` a esta guía. Si las ves, es hora de migrar.

El retiro va por etapas: primero la v1 queda **solo lectura** (subir, cambiar o borrar responde **410 Gone**;
consultar y descargar siguen funcionando) y después se **desactiva** (410 a todo). Un aplicativo que necesite
más tiempo puede quedar exento por un período acordado.

## 9. Documentos públicos (imágenes de correo)

Las imágenes que van dentro de un correo necesitan una URL que no caduque. Para eso el tipo documental se
marca como público (`visibility: "PUBLIC"` en `/document`). Los documentos de ese tipo:

- se guardan bajo el prefijo público (`aws.s3.prefijos-publicos`, por defecto `email/imagenes/`);
- traen `version.publicUrl`, una URL permanente que puedes pegar en el HTML del correo;
- son legibles por cualquiera que tenga la URL: **nunca** uses un tipo público para documentos personales.

Si el mismo contenido ya existía como archivo privado en el proyecto, la subida responde 400: registra las
imágenes públicas en un `bucketAwsId` dedicado a contenido público. Las imágenes v1 migradas conservan su URL
de siempre.

Con el antivirus activo, `publicUrl` viene vacío mientras la versión está en `PENDING_SCAN`: espera el evento
`DocumentAvailable` (o consulta el documento) y usa la URL entonces. Si la versión es rechazada, nunca recibirás
la URL. El nombre del archivo en S3 es aleatorio, así que nadie puede abrir la imagen antes de que se entregue.

## 10. Ejemplo en Java (sin librerías propias)

Para archivos pequeños basta la llamada única de la sección 1 (multipart/form-data). Para la carga directa
a S3, este es el flujo completo con lo que trae Java 17 (`java.net.http`) y Jackson, que ya viene con Spring Boot.
Para producción, agrega el manejo de errores: revisa el código de cada respuesta y reintenta `complete` con 409.

```java
HttpClient http = HttpClient.newHttpClient();
ObjectMapper json = new ObjectMapper();
String base = "http://amazon-services:8082/api/aws/v2/documents";
Path file = Path.of("contrato.pdf");

// 1) SHA-256 (sin cargar el archivo en memoria)
MessageDigest md = MessageDigest.getInstance("SHA-256");
try (InputStream in = new DigestInputStream(Files.newInputStream(file), md)) {
    in.transferTo(OutputStream.nullOutputStream());
}
String sha256 = HexFormat.of().formatHex(md.digest());

// 2) Pedir el ticket (201)
String body = json.writeValueAsString(Map.of("bucketAwsId", 7, "documentTypeId", 3,
        "fileName", file.getFileName().toString(), "contentType", "application/pdf",
        "sizeBytes", Files.size(file), "sha256", sha256));
JsonNode ticket = json.readTree(http.send(HttpRequest.newBuilder(URI.create(base + "/uploads"))
        .header("Authorization", "Bearer " + token)
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString()).body());

// 3) PUT a S3 con las cabeceras firmadas, menos host y content-length (las pone el cliente HTTP) (200)
HttpRequest.Builder put = HttpRequest.newBuilder(URI.create(ticket.get("url").asText()))
        .PUT(HttpRequest.BodyPublishers.ofFile(file));
ticket.get("headers").fields().forEachRemaining(h -> {
    if (!Set.of("host", "content-length").contains(h.getKey().toLowerCase(Locale.ROOT))) {
        h.getValue().forEach(v -> put.header(h.getKey(), v.asText()));
    }
});
http.send(put.build(), HttpResponse.BodyHandlers.discarding());

// 4) Confirmar (200; si responde 409, esperar unos segundos y repetir)
String uploadId = ticket.get("uploadId").asText();
HttpResponse<String> done = http.send(HttpRequest.newBuilder(URI.create(base + "/uploads/" + uploadId + "/complete"))
        .header("Authorization", "Bearer " + token)
        .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
String documentId = json.readTree(done.body()).get("id").asText();   // guarda este id, no la URL
```

Archivos de 100 MB o más: el ticket trae `multipart` en lugar de `url` (sección 2). Cambia el paso 3 por un
`PUT` de cada trozo (`BodyPublishers.fromPublisher(BodyPublishers.ofInputStream(...), largo)` sobre la porción
del archivo), guarda el `ETag` de cada respuesta y envíalos en el cuerpo de `complete`. Usa un tiempo de
espera largo en `complete`: el servicio lee el archivo para verificar el SHA-256.
