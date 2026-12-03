# Runbook: configurar AWS y desplegar el servicio documental

Orden recomendado: **dev → qa → prod**, una etapa a la vez. Cada etapa dice cómo verificarla y cómo revertirla.
Script de apoyo: `docs/aws/configurar-s3.sh` (lo ejecuta una persona con su perfil de AWS CLI v2 y python3).

## Etapa 0. Antes de empezar

- [ ] `./mvnw test` en verde y commit hecho (o el workflow **CI** de GitHub en verde).
- [ ] Respaldo de la base: `mysqldump -h <host> -u <usuario> -p amazon > amazon-$(date +%F).sql`.
- [ ] Datos a mano: nombre del bucket, región, rol IAM del servicio, orígenes web (si suben desde el navegador).

## Etapa 1. Bucket e IAM

```bash
cd docs/aws
export BUCKET=<bucket> REGION=us-east-1 ENTORNO=dev ROLE_NAME=<rol-del-servicio>
export KMS_ALIAS=alias/essenza-documentos-dev     # opcional: solo si hay datos personales o sensibles
export SNS_TOPIC=essenza-documentos-dev           # opcional: eventos para los aplicativos
export CORS_ORIGENES=https://app.tu-dominio.com   # opcional: carga directa desde el navegador

./configurar-s3.sh verificar     # estado actual (no cambia nada)
./configurar-s3.sh plan          # qué se va a cambiar
./configurar-s3.sh aplicar todo  # o paso a paso: aplicar acceso-publico, aplicar versionado, ...
./configurar-s3.sh env           # variables para el servicio
```

Qué hace `aplicar todo` (todo con respaldo previo en `./respaldo-<bucket>/`):

| Paso | Cambio | Conserva |
| --- | --- | --- |
| acceso-publico | Object Ownership = BucketOwnerEnforced; Block Public Access | Si hay lectura pública (imágenes de correo) deja permitida la policy |
| versionado | Versioning = Enabled | — |
| ciclo-vida | Abortar multipart a 7 días; versiones no actuales a 30 días | Las reglas existentes de otros equipos |
| tls | Deny sin TLS (Sid `SoloTLS`) | Los demás statements de la policy |
| kms | Crea la llave y el alias si no existen, rotación anual, cifrado por defecto con Bucket Key | — |
| sns | Crea el tópico (idempotente) | — |
| cors | Regla `essenza-carga-directa` (PUT) | Las demás reglas CORS |
| iam | Política en línea `essenza-documentos-s3-<entorno>` en el rol | Las demás políticas del rol |

**Verificar:** `./configurar-s3.sh verificar`.
**Revertir** con los respaldos de `./respaldo-<bucket>/`:

```bash
aws s3api put-bucket-policy --bucket $BUCKET --policy file://respaldo-$BUCKET/policy-<fecha>.json
aws s3api put-bucket-lifecycle-configuration --bucket $BUCKET --lifecycle-configuration file://respaldo-$BUCKET/lifecycle-<fecha>.json
aws s3api put-bucket-cors --bucket $BUCKET --cors-configuration file://respaldo-$BUCKET/cors-<fecha>.json
```

> No uses claves estáticas en producción: deja `AWS_ACCESS_KEY_ID` y `AWS_SECRET_ACCESS_KEY` vacías y el
> servicio usará el rol de la instancia o tarea.

## Etapa 2. Desplegar el servicio en modo observación

Variables (salida de `./configurar-s3.sh env` más las de base de datos):

```properties
AWS_REGION=us-east-1
AWS_S3_KMS_KEY_ID=alias/essenza-documentos-dev        # si aplicaste kms
AWS_S3_EVENTS_TOPIC_ARN=arn:aws:sns:...               # si aplicaste sns
AWS_SERVICES_ENFORCE_AUTH=false
AWS_S3_AUTHZ_MODE=observe
AWS_S3_SCAN_MODE=off
AWS_S3_JOBS_ENABLED=true
```

**Verificar:**
- `GET /actuator/health` → `UP`.
- Swagger (`/swagger-ui/index.html`) muestra *Documentos v2* y *Documentos v2 - Carga directa*.
- En MySQL existen las tablas nuevas: `managed_documents`, `document_versions`, `document_audit`,
  `upload_sessions`, `document_event_outbox`, `shedlock`, y la columna `s3_objects.active_hash`.
- Varias réplicas: es seguro. Cada tarea programada toma una fila de `shedlock` y la ejecuta una sola réplica
  (`select * from shedlock;` muestra quién la tuvo por última vez en `locked_by`).
- Una subida v1 de `notificacion` sigue funcionando igual (contrato sin cambios).

**Revertir:** desplegar la versión anterior. Las tablas y columnas nuevas no molestan a la versión vieja.

## Etapa 3. Observar (1–2 semanas)

Buscar en los logs:

| Texto | Qué dice | Qué hacer |
| --- | --- | --- |
| `Modo observacion` / rutas sin token (essenza-security) | Quién llama sin token | Pedir a ese equipo que envíe token, o marcar la ruta como pública |
| `[authz-observacion] Se rechazaría` | Accesos que la autorización por aplicativo bloquearía | Mirar los valores `application=`, `user_application_id=`, `company_id=` y ver cuál coincide con `application_id=` del bucket |

Métrica: `s3.authorization.denied{mode=observe}` debe tender a 0 antes de pasar a la etapa 5.

## Etapa 4. Activar la autenticación

`AWS_SERVICES_ENFORCE_AUTH=true` y redesplegar.
**Verificar:** una llamada sin token responde 401; los consumidores conocidos siguen funcionando;
`/actuator/health` sigue respondiendo `UP` sin token (el balanceador depende de eso).
**Revertir:** volver a `false`.

## Etapa 5. Activar la autorización por aplicativo

```properties
AWS_S3_AUTHZ_APPLICATION_CLAIM=<claim confirmado en la etapa 3>
AWS_S3_AUTHZ_MODE=enforce
```

**Verificar:** con el token de un aplicativo, pedir un documento de otro → 404. Los tokens de servicio
(servidor a servidor) siguen con acceso completo (`AWS_S3_AUTHZ_SERVICE_TOKENS_BYPASS=true`).
**Revertir:** `AWS_S3_AUTHZ_MODE=observe`.

## Etapa 6. Opcionales

**Exigir KMS en toda subida** (solo con `AWS_S3_KMS_KEY_ID` ya desplegado):
`./configurar-s3.sh aplicar solo-kms`.

**Antivirus (GuardDuty Malware Protection for S3):**
1. Consola de GuardDuty → *Malware Protection for S3* → *Enable* para el bucket, con **etiquetado activado**.
2. `AWS_S3_SCAN_MODE=guardduty` y redesplegar.
3. Verificar: subir un PDF por la v2; responde con versión `PENDING_SCAN` y en 1–2 minutos queda `AVAILABLE`.
   El archivo de prueba EICAR debe terminar `REJECTED`.

**Suscribir un aplicativo a sus eventos** (cola SQS del aplicativo):

```bash
aws sns subscribe --region $REGION --topic-arn <AWS_S3_EVENTS_TOPIC_ARN> --protocol sqs \
  --notification-endpoint arn:aws:sqs:$REGION:<cuenta>:<cola-del-aplicativo> \
  --attributes '{"RawMessageDelivery":"true","FilterPolicy":"{\"applicationId\":[\"10\"]}"}'
```

La cola necesita una policy que permita `sqs:SendMessage` desde el tópico (`aws:SourceArn` = ARN del tópico).
Los eventos se reintentan desde `document_event_outbox`; los que fallan 20 veces quedan `FAILED`:
`SELECT event_type, document_public_id, last_error FROM document_event_outbox WHERE status = 'FAILED';`

**Imágenes de correo por CloudFront:** sección 10 de `docs/S3_SEGURIDAD_BUCKET.md`. Al terminar, volver a
correr `./configurar-s3.sh aplicar acceso-publico` para que el bloqueo público quede completo.

## Etapa 7. Migrar archivos v1 y conciliar, por proyecto

```bash
API=https://<host>/api/aws; TOKEN=<token de servicio>; BUCKET_AWS_ID=<id>; ENTIDAD=<businessEntity>
while :; do
  R=$(curl -s -X POST "$API/v2/documents/migrations/v1?bucketAwsId=$BUCKET_AWS_ID&businessEntity=$ENTIDAD&maxFiles=500" \
        -H "Authorization: Bearer $TOKEN")
  echo "$R"
  [ "$(echo "$R" | python3 -c 'import json,sys; print(json.load(sys.stdin)["hasMore"])')" = "True" ] || break
done
curl -s "$API/v2/documents/reconciliation?bucketAwsId=$BUCKET_AWS_ID" -H "Authorization: Bearer $TOKEN" | python3 -m json.tool
```

- `failed > 0` → revisar el log (`No se pudo migrar el archivo v1`). Repetir la migración es seguro.
- `orphanKeys`: objetos en S3 sin registro. Revisarlos antes de borrar nada.
- `missingKeys`: registros sin objeto en S3: referencias rotas a investigar.

## Etapa 8. Adopción

1. Entregar `docs/API_V2_GUIA.md` a cada equipo consumidor y acordar su fecha de migración.
2. Seguir la métrica `s3.v1.requests{caller,operation}` (y el log `[v1-uso]`): dice qué aplicativo usa qué ruta v1.

## Etapa 9. Retiro de la v1 (reversible en cada paso)

| Paso | Variables | Efecto | Pasar al siguiente cuando… |
| --- | --- | --- | --- |
| 1. Anunciar | `AWS_S3_V1_DEPRECATED=true`, `AWS_S3_V1_SUNSET=aaaa-mm-dd`, `AWS_S3_V1_MIGRATION_GUIDE_URL=…` | Cabeceras `Deprecation`/`Sunset`/`Link`; nada cambia | Todos los equipos tienen fecha de migración |
| 2. Solo lectura | `AWS_S3_V1_MODE=read_only` (+ `AWS_S3_V1_EXEMPT_CALLERS=app1,app2` si alguno necesita más tiempo) | 410 a subir/cambiar/borrar; consultas y descargas siguen | `s3.v1.requests` con método distinto de GET en 0 y `s3.v1.blocked` sin aumentos durante 2 semanas |
| 3. Desactivar | `AWS_S3_V1_MODE=disabled` | 410 a toda la v1 | `s3.v1.blocked` en 0 durante 1 mes |
| 4. Borrar el código | — | Quitar `FilesAmazonS3Controller` y los servicios v1 sin uso desde la v2 | — |

Antes del paso 2 conviene migrar los archivos v1 a v2 (Etapa 7): así los documentos existentes también se
consultan por la v2. Para revertir cualquier paso basta con volver la variable a su valor anterior.
Ojo en el paso 4: la v2 reutiliza por dentro el servicio de subida y borrado de archivos (`FileUploadService`,
`FileLifecycleService`); solo se borran el controlador v1 y lo que deje de tener uso.

## Lista por entorno

| Etapa | dev | qa | prod |
| --- | --- | --- | --- |
| 0. Pruebas y respaldo | ☐ | ☐ | ☐ |
| 1. Bucket e IAM | ☐ | ☐ | ☐ |
| 2. Despliegue en observación | ☐ | ☐ | ☐ |
| 3. Observación | ☐ | ☐ | ☐ |
| 4. Autenticación | ☐ | ☐ | ☐ |
| 5. Autorización | ☐ | ☐ | ☐ |
| 6. Opcionales | ☐ | ☐ | ☐ |
| 7. Migración y conciliación | ☐ | ☐ | ☐ |
