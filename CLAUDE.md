# CLAUDE.md — amazon_services_essenza

Microservicio Spring Boot que abstrae servicios de AWS (S3, SNS) detrás de una API REST con arquitectura hexagonal y persistencia en MySQL.

## Stack

- Java 21, Spring Boot 3.5.7 (Web, Data JPA, Security, Validation, Actuator)
- AWS SDK v2 (BOM `software.amazon.awssdk:bom`, propiedad `aws.sdk.version` = 2.56.0): S3, SNS, SQS
- Apache Tika `tika-core` 3.3.2 (detección del tipo real del archivo por magic bytes)
- MySQL 8 (`mysql-connector-j`), H2 para tests
- MapStruct 1.5.5 (mappers entity↔DTO, generados por annotation processor)
- Lombok, springdoc-openapi 2.8.9 (Swagger UI)
- `com.essenza:essenza-security` 1.0.0 (lib interna de validación de tokens, publicada en GitHub Packages; la 2.0.0 la reimplementa sobre Nimbus con la misma API)

## Comandos

```bash
# Compilar
./mvnw compile

# Empaquetar / verificar completo
./mvnw clean package

# Correr la app
./mvnw spring-boot:run

# Tests
./mvnw test
```

CI: `.github/workflows/ci.yml` (GitHub Actions). Descarga `essenza-security` de GitHub Packages (repositorio `github-essenza-security` del pom) con el secret `ESSENZA_PACKAGES_TOKEN` (PAT classic `read:packages`; los paquetes Maven heredan los permisos de su repo y el GITHUB_TOKEN de este no los lee), levanta MySQL 8.4 como servicio y corre `./mvnw verify` (incluye las pruebas de integración con Testcontainers, que localmente se omiten sin Docker) Verificación mínima local = `./mvnw compile`.

## Arranque local

- Puerto: **8082**
- Todas las rutas de los módulos llevan prefijo **`/api/aws`** (ver `ApiPrefixConfiguration`). Ej: `POST /api/aws/sns/topics`.
- Swagger UI: `http://localhost:8082/swagger-ui/index.html` (excluido del prefijo).
- Actuator: `http://localhost:8082/actuator` (excluido del prefijo).

### Variables de entorno requeridas

| Variable | Descripción | Default |
|---|---|---|
| `DB_HOST` / `DB_PORT` / `DB_NAME` | MySQL | `localhost` / `3306` / `amazon` |
| `DB_USERNAME` / `DB_PASSWORD` | credenciales MySQL | `root` / **sin default (obligatoria)** |
| `AWS_ACCESS_KEY_ID` / `AWS_SECRET_ACCESS_KEY` | credenciales AWS; si vacías se usa `DefaultCredentialsProvider` (env, `~/.aws`, IAM role) | vacío |
| `AWS_REGION` | región AWS | `us-east-1` |
| `AWS_S3_KMS_KEY_ID` | llave KMS (ARN o alias) para SSE-KMS; vacío = cifrado por defecto del bucket | vacío |
| `AWS_S3_AUTHZ_MODE` | autorización por aplicativo en S3: `off`, `observe`, `enforce` | `observe` |

`spring.jpa.hibernate.ddl-auto: update` — las tablas/índices se crean solos al arrancar.

## Arquitectura

Hexagonal (ports & adapters) por módulo bajo `com.essenza.aws.modules.<módulo>`:

```
modules/
  amazonS3/                      # buckets, documents, files, presigned URLs
  amazonSNS/
    application/
      input/                     # puertos IN (un UseCase interface por operación)
      output/repository/         # puertos OUT (interfaces de repositorio)
      services/                  # implementa puertos IN; usa puertos OUT + SnsClient
    domain/dto/                  # DTOs por agregado (topics/subscriptions/notifications)
    infrastructure/
      config/                    # beans del cliente AWS (timeouts, retry)
      inbound/rest/              # controllers REST → usan puertos IN
      outbound/
        mappers/                 # MapStruct (+ JsonMapConverter para Map↔JSON)
        persistence/mysql/       # entidades JPA
        repositories/            # Jpa*Repository + *RepositoryAdapter (implementa puerto OUT)
shared/
  common/domain/                 # AuditInfo (entity) / AuditInfoDto (auditoría READ_ONLY)
  config/AwsProperties.java      # @ConfigurationProperties("aws") tipado
  exceptions/                    # NotFoundException, AwsServiceException, GlobalExceptionHandler
security/                        # Spring Security + filtros de essenza-security
```

### Reglas y convenciones importantes

- **Los servicios inyectan puertos** (`SnsTopicRepository`), nunca los adapters concretos.
- **Nunca envolver llamadas a AWS en `@Transactional`** — AWS se llama fuera de la transacción; los adapters manejan su propia tx. En `publish`, si SNS falla se persiste `status=FAILED` + `errorMessage` antes de lanzar `AwsServiceException`.
- Errores: `NotFoundException` → 404, `AwsServiceException` (envuelve `SnsException` con `awsErrorCode`) → 502, `IllegalArgumentException` → 400. Todo pasa por `GlobalExceptionHandler`.
- Listados paginados con `Page<T>`/`Pageable` (`@PageableDefault(20)`), desde controller hasta JPA.
- DTOs exponen `Map<String,String>` para attributes/tags/messageAttributes; las entidades guardan JSON TEXT vía `JsonMapConverter` (MapStruct `uses=`).
- Entidades extienden `AuditInfo` (`usrCrea`, `usrMod`, `createdAt`, `updatedAt`, soft delete `@SoftDelete`). En `AuditInfoDto` esos campos son `@JsonProperty(READ_ONLY)` — no aceptarlos en requests.
- Validaciones de negocio SNS: ARN regex, `policy` debe ser JSON IAM válido, `messageGroupId`/`messageDeduplicationId` solo en tópicos FIFO (ARN termina `.fifo`), `FifoTopic`/`ContentBasedDeduplication` NO son actualizables (AWS no lo permite).
- Métricas Micrometer: `sns.notifications.published{result=success|error}`.
- SNS `publishBatch` en chunks de 10 (límite de AWS), con tracking por mensaje.

## Gotchas conocidas

- **Credenciales AWS nunca en `application.yml`** — GitHub push protection ya bloqueó un push por esto. Usar env vars o IAM.
- `springdoc-openapi` debe ser ≥2.8.x con Spring Boot 3.5 (2.5.0 rompe con `NoSuchMethodError` en `ControllerAdviceBean`).
- `server.max-http-request-header-size: 32KB` está configurado por cookies grandes en localhost.
- Suscripciones `email`/`sms` quedan en `PENDING` hasta confirmación de AWS; SMS requiere salir del SMS sandbox (números verificados + límite de gasto).
- El paquete usa `amazonSNS`/`amazonS3` (camelCase histórico) — mantener consistencia, no renombrar sin refactor completo.
- `essenza-security` se descarga de GitHub Packages: cada máquina necesita en `~/.m2/settings.xml` un `<server>` con id `github-essenza-security` y un token `read:packages` (si ya está instalado en el `.m2` local se usa esa copia).
- **S3: objeto físico y referencia se registran juntos** vía `StoredObjectRegistry` (una transacción, `SELECT ... FOR UPDATE` sobre `s3_objects`). No crear referencias con `FilesAmazonS3Repository.create` cuando hay `s3ObjectId`: usar `addReference`, o la liberación del objeto puede cruzarse.
- `s3_objects` tiene `UNIQUE(bucket_aws_id, active_hash)`: `active_hash` = `content_hash` mientras el objeto está activo y NULL al liberarlo (o en filas anteriores). Como MySQL admite varios NULL en un índice único, Hibernate `ddl-auto=update` lo crea solo, sin migración manual. Las búsquedas de dedup usan `content_hash` (el más antiguo si hay duplicados históricos).
- Autorización por aplicativo en S3: `FileAccessPolicy`, `AWS_S3_AUTHZ_MODE=off|observe|enforce` (default `observe`, solo log `[authz-observacion]` + métrica `s3.authorization.denied`). Claim comparado con `bucket_aws.application_id`: `AWS_S3_AUTHZ_APPLICATION_CLAIM` (default `user_application_id`, pendiente de confirmar). `enforce` requiere también `AWS_SERVICES_ENFORCE_AUTH=true`.
- `PUT /files-amazon/actualizar/{id}` solo acepta `UpdateFileMetadataDto` (documentId, parentId, reference, expirationDate); los campos técnicos se ignoran.
- Auditoría: `usr_crea`/`usr_mod` salen del `user_id` del token (`AuditUserResolver`); sin token de usuario se guarda 1.
- Subidas S3: `UploadContentValidator` detecta el tipo real con Tika (no la extensión), rechaza `aws.s3.denied-mime-types` y aplica `documents.allowed_mime_types` (CSV, admite `image/*`) y `documents.max_size_bytes`. El tipo detectado es el que se guarda en S3.
- `S3StorageGateway.upload` recibe el SHA-256 en hex: se envía como `x-amz-checksum-sha256` y S3 rechaza bytes alterados. Seguridad del bucket e IAM: `docs/S3_SEGURIDAD_BUCKET.md`.
- Los clientes S3/SNS/SQS usan `AwsRetryStrategy.standardRetryStrategy()` con `maxAttempts = max-retries + 1`.
- **API v2 de documentos** (`/api/aws/v2/documents`, `ManagedDocumentController`): el consumidor usa un `id` UUID de documento y nunca bucket/clave/URL de S3. Tablas JPA nuevas: `managed_documents`, `document_versions`, `document_audit` (la tabla `documents` sigue siendo el catálogo de tipos documentales). Cada versión es una referencia de `amazon_s3_files` subida con `UploadFileUseCase`, así reutiliza dedup, checksum, Tika, KMS y autorización. Carpeta: `{bucket_folder}/tipo-{id}/{aaaa}/{mm}`. Borrado v2 = lógico (`DELETED`); la purga física es de la fase 4.
- La v1 (`/files-amazon`) sigue igual. Migración opcional: `POST /v2/documents/migrations/v1?bucketAwsId=&businessEntity=` (idempotente, por lotes; `reference` → `businessId`). Cada documento migrado tiene su propia referencia sobre el mismo objeto físico: v1 y v2 quedan independientes.
- **Carga directa v2** (`DirectUploadController`): `POST /v2/documents/uploads` → URL PUT prefirmada (fija tipo, tamaño, SHA-256 y SSE-KMS) → el cliente sube a S3 → `POST /v2/documents/uploads/{uploadId}/complete` verifica tamaño/SHA-256 con HeadObject, detecta el tipo real leyendo los primeros 8 KB y registra objeto + referencia + documento. Tabla `upload_sessions` (PENDING → PROCESSING → COMPLETED/REJECTED/EXPIRED; el "complete" es idempotente y atómico).
- Antivirus: `AWS_S3_SCAN_MODE=guardduty` deja cada versión nueva en `PENDING_SCAN` (descarga → 409 `DocumentNotReadyException`) hasta que `DocumentMaintenanceService` lee la etiqueta de GuardDuty. Solo aplica a documentos v2; la v1 no espera el antivirus.
- Retención: `PUT /v2/documents/{id}/legal-hold?enabled=true` impide la purga. La purga (`AWS_S3_PURGE_AFTER_DAYS`, default 30) pasa documentos DELETED a PURGED y libera sus referencias. Tareas en `DocumentJobsConfig` (`@EnableScheduling`, `AWS_S3_JOBS_ENABLED`).
- Eventos SNS de documentos (`AWS_S3_EVENTS_TOPIC_ARN`, vacío = desactivado): `DocumentAvailable`, `DocumentRejected`, `DocumentDeleted`, `DocumentPurged`, con atributos `eventType`, `applicationId`, `bucketAwsId` para filtrar suscripciones por aplicativo. Pasan por el outbox `document_event_outbox` (`DocumentEvents` encola dentro de la misma transacción que el cambio vía el puerto `TransactionRunner` / `SpringTransactionRunner`, y sus errores se propagan para revertirlo; las llamadas a S3 —subir, liberar— quedan fuera de esa transacción; `DocumentMaintenanceService.publishPendingEvents` publica cada 15 s con `SKIP LOCKED`, reintento exponencial hasta 1 h, FAILED tras 20 intentos; los SENT se borran a los 7 días). Entrega al menos una vez: atributo `eventId` para deduplicar.
- `AWS_S3_ENDPOINT_OVERRIDE` (p. ej. `http://localhost:4566`) apunta S3 a LocalStack/MinIO con path-style; vacío en AWS.
- Pruebas de integración: `DocumentsIntegrationTest` (Testcontainers: MySQL 8 + LocalStack S3). Se omiten sin Docker; solo ellas: `./mvnw test -Dtest=DocumentsIntegrationTest`.
- Conciliación S3 ↔ BD: `GET /v2/documents/reconciliation?bucketAwsId=` lista huérfanos (>24 h, sin registro activo) y registros sin objeto en S3 (solo lectura).
- Servicios de archivos v1 separados por responsabilidad: `FileUploadService` (subir, reemplazar), `FileQueryService` (consultas, descargas, URLs), `FileLifecycleService` (vínculos, metadatos, borrado) y `FileServiceSupport` (lógica compartida: autorización, ref-count, hash, claves, métricas). Los casos de uso y los controladores no cambiaron.
- Guía para consumidores de la API v2: `docs/API_V2_GUIA.md`.
- **Carga por partes** (archivos ≥ `AWS_S3_MULTIPART_THRESHOLD_BYTES`, 100 MB; máx. `AWS_S3_MULTIPART_MAX_SIZE_BYTES`, 50 GB): `initiate` crea el multipart en S3 y devuelve `UploadTicketDto.multipart` con una URL por parte (`partSize` crece para no pasar de 10.000 partes); `complete` recibe `{parts:[{partNumber,eTag}]}`, une las partes **antes** de reclamar la sesión (partes mal enviadas = 400 sin perder la carga) y verifica el SHA-256 leyendo el objeto (`S3StorageGateway.sha256Hex`) porque S3 no da el SHA-256 completo de un multipart. Rechazo/vencimiento abortan el multipart. `upload_sessions.multipart_upload_id`/`part_size_bytes`.
- **Retiro de la v1 por etapas**: `AWS_S3_V1_MODE` = `active` | `read_only` (410 a no-GET) | `disabled` (410 a todo), con `AWS_S3_V1_EXEMPT_CALLERS`; métrica `s3.v1.blocked`. Pasos y criterios en `docs/aws/RUNBOOK_DESPLIEGUE.md` (Etapa 9).
- **Monitoreo**: `DocumentOperationsMonitor` publica gauges (`documents.outbox.pending|failed|oldest_pending_seconds`, `documents.scan.pending|oldest_pending_seconds`, `documents.uploads.stuck`) leídos cada minuto vía el puerto `DocumentOperationsStats` (`JpaDocumentOperationsStats`). Umbrales de alerta y cómo conectar CloudWatch/Prometheus (pendiente de decidir) en `docs/OBSERVABILIDAD.md`. Actuator expone `health,info,metrics` (`MANAGEMENT_ENDPOINTS`); `/actuator/health/**` es público (balanceador), el resto pide token.
- **Conciliación**: "en uso" = fila activa en `s3_objects` **o** en `amazon_s3_files` (archivos v1 anteriores a la dedup no tienen `s3_objects`). `POST /v2/documents/reconciliation/orphans/delete` (dryRun por defecto) re-verifica cada clave (prefijo del proyecto, sin registro, >24 h por ListObjects) antes de borrar; se niega si el proyecto no tiene `bucket_folder`.
- **Trazabilidad**: `shared/web/RequestIdFilter` (primer filtro) acepta `X-Request-Id` válido del cliente o genera un UUID, lo pone en el MDC (`requestId`, visible en cada línea de log vía `logging.pattern.level`) y lo devuelve en la respuesta (expuesto por CORS). Las tareas programadas usan `RequestIds.runAsJob` (`job-<nombre>-<id>`). `DocumentEvent.requestId` viaja en el cuerpo y como atributo SNS.
- **Límite de peticiones** (`RateLimitInterceptor`, en `/files-amazon/**` y `/v2/documents/**`): token bucket en memoria por aplicativo (claim `application`, sujeto o IP), 429 + `Retry-After`, métrica `s3.rate_limited{caller}`. Apagado por defecto (`AWS_S3_RATE_LIMIT_ENABLED`, `..._PER_MINUTE`=600, `..._BURST`=100; `aws.s3.rate-limit.overrides.<app>`, 0 = sin límite). Es por réplica.
- **Tareas programadas con ShedLock** (`shared/scheduling/SchedulerLockConfig`, `@EnableScheduling` + `@EnableSchedulerLock`): cada método de `DocumentJobsConfig` (un `@Component`, no `@Configuration`, para que el proxy de ShedLock lo envuelva) lleva `@SchedulerLock` con `lockAtMostFor`/`lockAtLeastFor`; con varias réplicas solo una ejecuta cada tarea. La tabla `shedlock` la crea JPA vía `ShedLockEntity` (no se usa por JPA). Bloqueo con hora de la base (`usingDbTime`). Al agregar una tarea nueva, ponerle `@SchedulerLock` con nombre único.
- **Documentos públicos v2**: tipo documental con `visibility = PUBLIC` (columna en `documents`) → la versión se guarda bajo el primer `aws.s3.prefijos-publicos` (`{prefijo}tipo-{id}/{aaaa}/{mm}`) y `document_versions.public_url` guarda la URL permanente (`AWS_S3_PUBLIC_BASE_URL` para CloudFront; vacío = URL regional de S3). Lógica en `PublicDocuments`. La `publicUrl` solo se expone cuando la versión está `AVAILABLE` (oculta en `PENDING_SCAN`/`REJECTED`). Si la dedup reutiliza un objeto privado se revierte con 400 (su URL daría 403).
- **Retiro de la v1**: `V1DeprecationInterceptor` (solo `/api/aws/files-amazon/**`) cuenta `s3.v1.requests{caller,operation}` siempre y, con `AWS_S3_V1_DEPRECATED=true`, añade `Deprecation`/`Sunset` (`AWS_S3_V1_SUNSET`)/`Link`.
- Configuración de AWS y despliegue por etapas: `docs/aws/RUNBOOK_DESPLIEGUE.md` y el script `docs/aws/configurar-s3.sh` (verificar | plan | aplicar <paso> | env), que respalda y conserva la configuración existente del bucket.
