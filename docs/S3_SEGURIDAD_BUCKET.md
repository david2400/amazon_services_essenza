# Seguridad del bucket S3 e IAM (fase 2)

Esta guía la aplica una persona con su perfil de AWS CLI; la aplicación no cambia nada en AWS.
Reemplaza `<BUCKET>`, `<CUENTA>`, `<REGION>` y `<ENTORNO>` (dev, qa, prod).

## 1. Credenciales del servicio: rol IAM, no llaves estáticas

`S3ClientConfig` usa `DefaultCredentialsProvider` cuando `AWS_ACCESS_KEY_ID` y `AWS_SECRET_ACCESS_KEY`
están vacías: en EC2, ECS o EKS toma el rol de la instancia o tarea. En producción deja esas variables
vacías y asigna el rol de la sección 2.

## 2. Política IAM de mínimo privilegio para el servicio

Solo lo que el código usa (`PutObject`, `GetObject`, `DeleteObject`, URLs prefirmadas de lectura) y solo
sobre los objetos del bucket. Sin `s3:*`, sin `ListAllMyBuckets`.

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Sid": "ObjetosDelServicioDocumental",
      "Effect": "Allow",
      "Action": ["s3:PutObject", "s3:GetObject", "s3:DeleteObject", "s3:AbortMultipartUpload"],
      "Resource": "arn:aws:s3:::<BUCKET>/*"
    },
    {
      "Sid": "LlaveKmsDeDocumentos",
      "Effect": "Allow",
      "Action": ["kms:GenerateDataKey", "kms:Decrypt"],
      "Resource": "arn:aws:kms:<REGION>:<CUENTA>:key/<ID_LLAVE>"
    }
  ]
}
```

Cuando la fase 3 fije el prefijo `<ENTORNO>/<aplicativo>/...`, cambia el `Resource` a
`arn:aws:s3:::<BUCKET>/<ENTORNO>/*` para que un entorno no pueda tocar los objetos de otro.

## 3. Bloqueo de acceso público y propietario de objetos

```bash
aws s3api put-public-access-block --bucket <BUCKET> --public-access-block-configuration \
  BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true
aws s3api put-bucket-ownership-controls --bucket <BUCKET> \
  --ownership-controls 'Rules=[{ObjectOwnership=BucketOwnerEnforced}]'
```

> El bucket con imágenes de correo (`email/imagenes/`, ver `S3_IMAGENES_CORREO.md`) hoy depende de una
> bucket policy pública: no le apliques `BlockPublicPolicy=true` hasta moverlo a CloudFront (fase 4).

## 4. Bucket policy: solo TLS y solo cifrado KMS

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Sid": "SoloTLS",
      "Effect": "Deny",
      "Principal": "*",
      "Action": "s3:*",
      "Resource": ["arn:aws:s3:::<BUCKET>", "arn:aws:s3:::<BUCKET>/*"],
      "Condition": {"Bool": {"aws:SecureTransport": "false"}}
    },
    {
      "Sid": "SoloSubidasConSseKms",
      "Effect": "Deny",
      "Principal": "*",
      "Action": "s3:PutObject",
      "Resource": "arn:aws:s3:::<BUCKET>/*",
      "Condition": {"StringNotEquals": {"s3:x-amz-server-side-encryption": "aws:kms"}}
    }
  ]
}
```

Aplica `SoloSubidasConSseKms` **solo después** de configurar `AWS_S3_KMS_KEY_ID`; si no, las subidas del
servicio se rechazarán.

## 5. Cifrado con KMS

1. Crea una llave simétrica (`aws kms create-key --description "essenza documentos <ENTORNO>"`) y un alias
   (`aws kms create-alias --alias-name alias/essenza-documentos-<ENTORNO> --target-key-id <ID>`).
2. Activa la rotación anual: `aws kms enable-key-rotation --key-id <ID>`.
3. Configura el servicio: `AWS_S3_KMS_KEY_ID=alias/essenza-documentos-<ENTORNO>`. Cada subida se cifra con
   SSE-KMS y Bucket Key (menos llamadas a KMS y menos costo).
4. Opcional: cifrado por defecto del bucket con la misma llave, para objetos subidos fuera del servicio:

```bash
aws s3api put-bucket-encryption --bucket <BUCKET> --server-side-encryption-configuration \
  '{"Rules":[{"ApplyServerSideEncryptionByDefault":{"SSEAlgorithm":"aws:kms","KMSMasterKeyID":"alias/essenza-documentos-<ENTORNO>"},"BucketKeyEnabled":true}]}'
```

Solo hace falta si se guardan datos personales o sensibles; si no, el cifrado por defecto de S3 (SSE-S3)
es suficiente y `AWS_S3_KMS_KEY_ID` se deja vacía.

## 6. Versionado y ciclo de vida

```bash
aws s3api put-bucket-versioning --bucket <BUCKET> --versioning-configuration Status=Enabled
aws s3api put-bucket-lifecycle-configuration --bucket <BUCKET> --lifecycle-configuration '{
  "Rules": [
    {"ID": "abortar-multipart", "Status": "Enabled", "Filter": {},
     "AbortIncompleteMultipartUpload": {"DaysAfterInitiation": 7}},
    {"ID": "versiones-no-actuales", "Status": "Enabled", "Filter": {},
     "NoncurrentVersionExpiration": {"NoncurrentDays": 30}}
  ]
}'
```

## 7. Lo que el servicio ya hace en cada subida

| Control | Dónde | Configuración |
| --- | --- | --- |
| Checksum SHA-256 (S3 rechaza bytes alterados) | `AwsS3StorageGateway` | Siempre |
| SSE-KMS + Bucket Key | `AwsS3StorageGateway` | `AWS_S3_KMS_KEY_ID` |
| Tipo real por contenido (Apache Tika), no por extensión | `UploadContentValidator` | Siempre |
| Ejecutables y scripts rechazados | `UploadContentValidator` | `aws.s3.denied-mime-types` |
| Tipos y tamaño máximo por tipo documental | `UploadContentValidator` | columnas `documents.allowed_mime_types`, `documents.max_size_bytes` |

Métricas nuevas: `s3.files.operation.duration{operation, result}`, `s3.files.size` y `s3.files.rejected{reason}`.

## 8. Carga directa desde el navegador (CORS)

La API v2 (`POST /v2/documents/uploads`) devuelve una URL `PUT` prefirmada. Si el cliente es un navegador,
el bucket necesita CORS para los orígenes de tus front-ends:

```bash
aws s3api put-bucket-cors --bucket <BUCKET> --cors-configuration '{
  "CORSRules": [{
    "AllowedOrigins": ["https://app.tu-dominio.com"],
    "AllowedMethods": ["PUT"],
    "AllowedHeaders": ["content-type", "content-length", "x-amz-checksum-sha256",
                       "x-amz-sdk-checksum-algorithm", "x-amz-server-side-encryption",
                       "x-amz-server-side-encryption-aws-kms-key-id",
                       "x-amz-server-side-encryption-bucket-key-enabled", "cache-control"],
    "ExposeHeaders": ["ETag"],
    "MaxAgeSeconds": 3000
  }]
}'
```

Los servicios backend no necesitan CORS. El cliente debe enviar exactamente las cabeceras que devuelve
`headers` en la respuesta: forman parte de la firma y S3 rechaza el PUT si faltan o cambian.

## 9. Antivirus con GuardDuty Malware Protection for S3

1. En la consola de GuardDuty: *Malware Protection for S3* → habilitar para `<BUCKET>` (todo el bucket o
   los prefijos de documentos), con **etiquetado de objetos activado**.
2. Configura el servicio: `AWS_S3_SCAN_MODE=guardduty`.
3. Al rol del servicio agrégale `s3:GetObjectTagging` sobre `arn:aws:s3:::<BUCKET>/*`.

Con el modo activo, cada versión nueva queda `PENDING_SCAN` (la descarga responde 409) hasta que la tarea
programada lee la etiqueta `GuardDutyMalwareScanStatus`: `NO_THREATS_FOUND` la deja disponible;
`THREATS_FOUND`, o ningún resultado en 2 horas, la rechaza y libera su referencia. Costo de referencia en la
documentación: USD 0,09 por GB escaneado y USD 0,215 por cada 1.000 objetos (us-east-1).

Imágenes públicas: el servicio no entrega `publicUrl` hasta que la versión queda `AVAILABLE`, y la clave lleva
un UUID aleatorio, así que nadie la conoce antes. Como defensa adicional (por ejemplo, si un contenido con
amenaza coincide con uno ya publicado), agrega a la bucket policy esta sentencia, que bloquea la lectura de
cualquier objeto que GuardDuty marcó como malicioso:

```json
{
  "Sid": "DenegarObjetosConAmenaza",
  "Effect": "Deny",
  "Principal": "*",
  "Action": "s3:GetObject",
  "Resource": "arn:aws:s3:::<BUCKET>/*",
  "Condition": {"StringEquals": {"s3:ExistingObjectTag/GuardDutyMalwareScanStatus": "THREATS_FOUND"}}
}
```

No uses la variante "denegar si NO es `NO_THREATS_FOUND`": los objetos subidos antes de activar GuardDuty no
tienen etiqueta y quedarían bloqueados (incluidas las imágenes de correos ya enviados).

## 10. Imágenes públicas por CloudFront (reemplaza la bucket policy pública)

1. Mueve las imágenes de correo a un bucket público dedicado o deja el prefijo `email/imagenes/` y crea una
   distribución de CloudFront con **Origin Access Control (OAC)** apuntando al bucket.
2. Bucket policy que solo permite a esa distribución:

```json
{
  "Version": "2012-10-17",
  "Statement": [{
    "Sid": "SoloCloudFront",
    "Effect": "Allow",
    "Principal": {"Service": "cloudfront.amazonaws.com"},
    "Action": "s3:GetObject",
    "Resource": "arn:aws:s3:::<BUCKET>/email/imagenes/*",
    "Condition": {"StringEquals": {"AWS:SourceArn": "arn:aws:cloudfront::<CUENTA>:distribution/<ID_DISTRIBUCION>"}}
  }]
}
```

3. Quita la sentencia `PublicReadEmailImagenes` (ver `s3-imagenes-publicas.sh`) y activa `BlockPublicPolicy`.
4. Las URLs ya enviadas en correos apuntan a `s3.amazonaws.com`: mantén la lectura pública del prefijo hasta
   que esos correos dejen de importar, o publica las nuevas con el dominio de CloudFront.

## 11. Tareas programadas del servicio

| Tarea | Frecuencia | Qué hace |
| --- | --- | --- |
| Antivirus | 1 min | Resuelve versiones `PENDING_SCAN` (solo con `AWS_S3_SCAN_MODE=guardduty`) |
| Cargas abandonadas | 10 min | Sesiones de carga directa vencidas → `EXPIRED` y borra lo subido |
| Purga | 1 h | Documentos `DELETED` hace más de `AWS_S3_PURGE_AFTER_DAYS` (30) y sin retención legal → `PURGED`, libera su contenido |

Se desactivan con `AWS_S3_JOBS_ENABLED=false`. Son idempotentes: pueden correr en varias instancias.
