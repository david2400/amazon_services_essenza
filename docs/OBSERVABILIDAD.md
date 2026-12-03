# Observabilidad: qué vigilar y cuándo alertar

El servicio publica métricas con Micrometer. Hoy se consultan en `/actuator/metrics/<nombre>` (con token);
para alertas automáticas hay que conectar un sistema de monitoreo (ver el final).

## Alertas recomendadas

| Métrica | Alerta si… | Qué significa | Qué revisar |
| --- | --- | --- | --- |
| `documents.outbox.oldest_pending_seconds` | > 900 (15 min) durante 5 min | Los eventos no salen hacia SNS: los aplicativos no se enteran de documentos nuevos | Permisos `sns:Publish` del rol, ARN del tópico, logs de `SnsDocumentEventPublisher`, que alguna réplica tenga las tareas activas |
| `documents.outbox.failed` | > 0 | Eventos que agotaron 20 reintentos | `select * from document_event_outbox where status='FAILED'` (columna `last_error`); se reencolan con `update … set status='PENDING', attempts=0, next_attempt_at=utc_timestamp()` |
| `documents.scan.oldest_pending_seconds` | > 1800 (30 min) | GuardDuty no está etiquetando: los documentos se quedan sin poder descargarse | Que Malware Protection siga activo en el bucket, `s3:GetObjectTagging` en el rol. A las 2 h se rechazan solos (`scan-timeout`) |
| `documents.scan.rejected{reason=threat}` | aumenta | Alguien subió malware | Ver `document_audit` (acción `SCAN_THREAT`): qué aplicativo y usuario |
| `documents.uploads.stuck` | > 0 durante 15 min | Una carga directa se quedó a mitad de la confirmación (caída durante `complete`) | La sesión en `upload_sessions` (`status='PROCESSING'`); el cliente puede reintentar `complete` |
| `s3.rate_limited` | aumenta mucho para un aplicativo | Ese aplicativo superó su límite: posible ciclo o error | Logs `[rate-limit]` con el aplicativo y la ruta |
| `s3.v1.requests` | (informativa) | Quién sigue usando la v1 | Para planear el retiro |
| `s3.reconciliation.orphans_deleted` | (informativa) | Se borraron huérfanos | Logs `[conciliacion]` con cada clave borrada |
| `/actuator/health` | distinto de `UP` | Base de datos u otro componente caído | Logs del servicio |

Las métricas `documents.outbox.*`, `documents.scan.pending|oldest_pending_seconds` y `documents.uploads.stuck`
se recalculan cada minuto en cada réplica (`DocumentOperationsMonitor`): todas las réplicas reportan el mismo
valor, así que en un tablero use el **máximo**, no la suma.

## Rastrear una petición

Cada línea de log lleva el `X-Request-Id` entre corchetes (`INFO [notif-1234…]`). El mismo id vuelve en la
respuesta y viaja en los eventos SNS (`requestId`). Las tareas programadas usan `job-<tarea>-<id>`.

## Conectar un sistema de monitoreo (decisión pendiente)

Elija uno; las métricas no cambian.

- **CloudWatch** (natural si todo está en AWS): agregar `io.micrometer:micrometer-registry-cloudwatch2`, dar
  `cloudwatch:PutMetricData` al rol y crear las alarmas de la tabla con notificación a un tópico SNS de
  operaciones. Cada métrica personalizada cuesta en CloudWatch: envíe solo las de la tabla (con un
  `MeterFilter`) para no pagar por las etiquetas de todos los contadores.
- **Prometheus + Grafana** (si ya existe en la empresa): agregar `io.micrometer:micrometer-registry-prometheus`,
  exponer `prometheus` en `MANAGEMENT_ENDPOINTS` y publicar actuator solo en la red interna
  (`management.server.port` en otro puerto, sin salida a internet), porque Prometheus no envía token.

Ejemplo de regla en Prometheus:

```yaml
- alert: DocumentosEventosAtascados
  expr: max(documents_outbox_oldest_pending_seconds) > 900
  for: 5m
  annotations:
    summary: "Eventos de documentos sin publicar hace más de 15 minutos"
```

## Limpieza de huérfanos (conciliación)

1. `GET /api/aws/v2/documents/reconciliation?bucketAwsId=<id>` → revise `orphanKeys`.
2. `POST /api/aws/v2/documents/reconciliation/orphans/delete?bucketAwsId=<id>` con
   `{"keys": [...]}` → **simulación** (`dryRun=true` por defecto): `deleted` es lo que se borraría.
3. Repita con `&dryRun=false` para borrar. Cada clave se verifica de nuevo justo antes: dentro de la carpeta del
   proyecto, sin registro en `s3_objects` ni en `amazon_s3_files`, y con más de 24 h. Con versionado activo en
   el bucket, el borrado se puede deshacer hasta que el lifecycle expire las versiones anteriores.
