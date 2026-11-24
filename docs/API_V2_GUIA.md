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
- Hasta 5 GB por archivo.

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

Cuerpo del mensaje: `{ type, documentId, bucketAwsId, applicationId, businessEntity, businessId, versionNo, reason, occurredAt }`.
La entrega es **al menos una vez**: descarta duplicados con el atributo `eventId`.

## 7. Errores

| Código | Significado | Qué hacer |
| --- | --- | --- |
| 400 | Datos o archivo inválidos (tipo no permitido, tamaño, metadata) | Corregir y reenviar |
| 401 | Sin token o token inválido | Renovar el token |
| 404 | No existe o no es de tu aplicativo | Revisar el `id` y el `bucketAwsId` |
| 409 | Aún en proceso (carga sin terminar, antivirus) | Reintentar en unos segundos |
| 502 | Falla de AWS | Reintentar con espera |

## 8. Migrar tus archivos v1

El equipo del servicio ejecuta `POST /v2/documents/migrations/v1?bucketAwsId=<tu proyecto>&businessEntity=<entidad>`
por lotes. Cada archivo v1 pasa a ser un documento v2 (el `reference` queda como `businessId` y el id v1 en
`metadata.v1FileId`). La v1 sigue funcionando mientras migras: los dos comparten el mismo archivo físico sin
depender uno del otro.

Durante la transición el servicio mide quién sigue usando la v1 (métrica `s3.v1.requests{caller,operation}` y
log `[v1-uso]`). Cuando se anuncie la fecha de retiro, las respuestas v1 traerán las cabeceras `Deprecation`,
`Sunset` (fecha de apagado) y `Link` a esta guía. Si las ves, es hora de migrar.

## 9. Documentos públicos (imágenes de correo)

Las imágenes que van dentro de un correo necesitan una URL que no caduque. Para eso el tipo documental se
marca como público (`visibility: "PUBLIC"` en `/document`). Los documentos de ese tipo:

- se guardan bajo el prefijo público (`aws.s3.prefijos-publicos`, por defecto `email/imagenes/`);
- traen `version.publicUrl`, una URL permanente que puedes pegar en el HTML del correo;
- son legibles por cualquiera que tenga la URL: **nunca** uses un tipo público para documentos personales.

Si el mismo contenido ya existía como archivo privado en el proyecto, la subida responde 400: registra las
imágenes públicas en un `bucketAwsId` dedicado a contenido público. Con el antivirus activo, la URL pública
funciona aunque la versión siga en `PENDING_SCAN`. Las imágenes v1 migradas conservan su URL de siempre.

## 10. Cliente Java

Si tu aplicativo es Java 17+, usa `clients/essenza-documentos-client` (`mvn install` en esa carpeta). Hace la
carga directa a S3 (con SHA-256 y reintentos), la descarga con verificación y traduce los errores a
`DocumentosException`. Ejemplos en su `README.md`.
