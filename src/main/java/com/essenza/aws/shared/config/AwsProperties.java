package com.essenza.aws.shared.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@Data
@Validated
@ConfigurationProperties(prefix = "aws")
public class AwsProperties {

    private String accessKeyId;

    private String secretKey;

    @NotNull
    private String region = "us-east-1";

    private Sns sns = new Sns();

    private Sqs sqs = new Sqs();

    private S3 s3 = new S3();

    @Data
    public static class Sns {
        @NotNull
        private Duration apiCallTimeout = Duration.ofSeconds(15);

        @NotNull
        private Duration apiCallAttemptTimeout = Duration.ofSeconds(5);

        @Min(0)
        private int maxRetries = 3;
    }

    @Data
    public static class Sqs {
        /** Debe superar el long polling máximo de ReceiveMessage (WaitTimeSeconds = 20s). */
        @NotNull
        private Duration apiCallTimeout = Duration.ofSeconds(30);

        @NotNull
        private Duration apiCallAttemptTimeout = Duration.ofSeconds(25);

        @Min(0)
        private int maxRetries = 3;
    }

    @Data
    public static class S3 {
        /**
         * Prefijos de clave cuyos objetos se sirven públicamente (bucket policy o CloudFront).
         * Los objetos bajo estos prefijos se suben con Cache-Control de larga duración y
         * Content-Disposition: inline. Variable de entorno: AWS_S3_PREFIJOS_PUBLICOS (separados por coma).
         */
        private List<String> prefijosPublicos = new ArrayList<>(List.of("email/imagenes/"));

        /** Cache-Control para objetos públicos. Las claves son UUID y nunca se sobrescriben. */
        @NotNull
        private String cacheControlPublico = "public, max-age=31536000, immutable";

        /** Timeout total de la llamada a S3 (debe cubrir subidas de archivos grandes). */
        @NotNull
        private Duration apiCallTimeout = Duration.ofMinutes(2);

        /** Timeout por intento individual de la llamada a S3. */
        @NotNull
        private Duration apiCallAttemptTimeout = Duration.ofSeconds(30);

        @Min(0)
        private int maxRetries = 3;

        /** TTL máximo permitido para URLs prefirmadas de descarga. */
        @NotNull
        private Duration presignedUrlMaxTtl = Duration.ofHours(1);

        /**
         * Base de las URLs permanentes de documentos públicos, p. ej. el dominio de CloudFront
         * {@code https://cdn.tu-dominio.com}. Vacío = URL regional de S3. Variable: AWS_S3_PUBLIC_BASE_URL.
         */
        private String publicBaseUrl;

        /**
         * Endpoint propio de S3 (LocalStack, MinIO) para desarrollo y pruebas, p. ej.
         * {@code http://localhost:4566}. Vacío en AWS. Variable: AWS_S3_ENDPOINT_OVERRIDE.
         */
        private String endpointOverride;

        /**
         * ARN o alias de la llave KMS para cifrar los objetos (SSE-KMS con Bucket Key).
         * Vacío: no se envía cabecera de cifrado y aplica el cifrado por defecto del bucket
         * (SSE-S3 como mínimo). Variable: AWS_S3_KMS_KEY_ID.
         */
        private String kmsKeyId;

        /**
         * Tipos MIME rechazados siempre, según el contenido real del archivo (no la extensión):
         * ejecutables y scripts. Los tipos documentales pueden restringir más con allowed_mime_types.
         */
        private List<String> deniedMimeTypes = new ArrayList<>(List.of(
                "application/x-msdownload",
                "application/x-dosexec",
                "application/x-msdos-program",
                "application/x-executable",
                "application/x-elf",
                "application/x-mach-binary",
                "application/x-sharedlib",
                "application/java-archive",
                "application/java-vm",
                "application/x-sh",
                "application/x-bat",
                "application/x-msi",
                "application/vnd.microsoft.portable-executable"));

        /** Carga directa a S3 con URL prefirmada (API v2). */
        @NotNull
        private DirectUpload directUpload = new DirectUpload();

        /** Antivirus de los archivos subidos. */
        @NotNull
        private Scan scan = new Scan();

        /** Límite de peticiones por aplicativo en las APIs de archivos (v1 y v2). */
        @NotNull
        private RateLimit rateLimit = new RateLimit();

        @Data
        public static class RateLimit {
            /** Variable: AWS_S3_RATE_LIMIT_ENABLED. Apagado por defecto: medir antes de activar. */
            private boolean enabled = false;

            /** Peticiones por minuto sostenidas por aplicativo (y por réplica). */
            @jakarta.validation.constraints.Positive
            private int requestsPerMinute = 600;

            /** Ráfaga: peticiones seguidas permitidas antes de que aplique el ritmo. */
            @jakarta.validation.constraints.Positive
            private int burst = 100;

            /** Límites propios por aplicativo (claim application o sujeto); 0 = sin límite. */
            private java.util.Map<String, Integer> overrides = new java.util.HashMap<>();
        }

        /** Retiro gradual de la API v1 (/files-amazon). */
        @NotNull
        private V1 v1 = new V1();

        @Data
        public static class V1 {
            /**
             * Etapas del retiro: ACTIVE (normal), READ_ONLY (solo GET: no se suben ni cambian archivos; 410 a lo
             * demás), DISABLED (410 a todo). Reversible en cualquier momento. Variable: AWS_S3_V1_MODE.
             */
            public enum Mode { ACTIVE, READ_ONLY, DISABLED }

            @NotNull
            private Mode mode = Mode.ACTIVE;

            /**
             * Aplicativos (claim application o sujeto, como en la métrica s3.v1.requests) que pueden seguir usando
             * la v1 completa mientras terminan de migrar. Variable: AWS_S3_V1_EXEMPT_CALLERS (separados por coma).
             */
            private List<String> exemptCallers = new ArrayList<>();

            /** Envía las cabeceras Deprecation/Sunset/Link en la v1. Variable: AWS_S3_V1_DEPRECATED. */
            private boolean deprecated = false;

            /** Fecha desde la que la v1 se considera deprecada (cabecera Deprecation). */
            private java.time.LocalDate deprecatedSince;

            /** Fecha prevista de retiro (cabecera Sunset). Variable: AWS_S3_V1_SUNSET (aaaa-mm-dd). */
            private java.time.LocalDate sunset;

            /** URL de la guía de migración (cabecera Link rel="deprecation"). */
            private String migrationGuideUrl;
        }

        /** Eventos de documentos en SNS. */
        @NotNull
        private Events events = new Events();

        @Data
        public static class Events {
            /** ARN del tópico SNS. Vacío = no se publican eventos. Variable: AWS_S3_EVENTS_TOPIC_ARN. */
            private String topicArn;
        }

        /** Retención, purga y tareas de mantenimiento. */
        @NotNull
        private Retention retention = new Retention();

        @Data
        public static class DirectUpload {
            /** Vigencia de la URL de subida. Variable: AWS_S3_DIRECT_UPLOAD_TTL. */
            @NotNull
            private Duration ttl = Duration.ofMinutes(15);

            /** Tamaño máximo de un PUT directo (S3 admite hasta 5 GB en un solo PUT). */
            @Min(1)
            private long maxSizeBytes = 5L * 1024 * 1024 * 1024;

            /**
             * Desde este tamaño la carga es por partes (multipart): reanudable y sin el límite de 5 GB.
             * Variable: AWS_S3_MULTIPART_THRESHOLD_BYTES.
             */
            @Min(5L * 1024 * 1024)
            private long multipartThresholdBytes = 100L * 1024 * 1024;

            /** Tamaño de cada parte (mínimo 5 MB, regla de S3). Se agranda solo si harían falta más de 10.000 partes. */
            @Min(5L * 1024 * 1024)
            private long partSizeBytes = 64L * 1024 * 1024;

            /**
             * Tamaño máximo de una carga por partes. Al completar, el servicio lee el objeto entero para
             * verificar su SHA-256 (≈ 30–60 s por cada 5 GB). Variable: AWS_S3_MULTIPART_MAX_SIZE_BYTES.
             */
            @Min(1)
            private long multipartMaxSizeBytes = 50L * 1024 * 1024 * 1024;

            /** Vigencia de las URLs de las partes (los archivos grandes tardan en subir). */
            @NotNull
            private Duration multipartTtl = Duration.ofHours(6);

            /** Bytes que se leen del objeto subido para detectar su tipo real. */
            @Min(512)
            private int inspectBytes = 8192;
        }

        @Data
        public static class Scan {

            public enum Mode { OFF, GUARDDUTY }

            /**
             * OFF: sin antivirus. GUARDDUTY: las versiones subidas quedan PENDING_SCAN hasta que
             * GuardDuty Malware Protection for S3 etiqueta el objeto. Variable: AWS_S3_SCAN_MODE.
             */
            @NotNull
            private Mode mode = Mode.OFF;

            /** Etiqueta que escribe GuardDuty en el objeto. */
            @NotNull
            private String tagKey = "GuardDutyMalwareScanStatus";

            /** Valor de la etiqueta cuando no se encontró malware. */
            @NotNull
            private String cleanValue = "NO_THREATS_FOUND";

            /** Valores que rechazan el archivo. Otros valores (FAILED, ACCESS_DENIED...) se reintentan. */
            private List<String> rejectValues = new ArrayList<>(List.of("THREATS_FOUND"));

            /** Si tras este tiempo no hay resultado, la versión se rechaza. */
            @NotNull
            private Duration timeout = Duration.ofHours(2);
        }

        @Data
        public static class Retention {

            /** Activa las tareas programadas (purga, antivirus, cargas abandonadas). Variable: AWS_S3_JOBS_ENABLED. */
            private boolean jobsEnabled = true;

            /** Días que un documento borrado conserva su contenido antes de la purga física. */
            @Min(0)
            private int purgeAfterDays = 30;

            /** Documentos que procesa cada ejecución de la purga. */
            @Min(1)
            private int batchSize = 100;
        }

        /** Autorización por aplicativo sobre buckets y archivos. */
        @NotNull
        private Authorization authorization = new Authorization();

        @Data
        public static class Authorization {

            public enum Mode { OFF, OBSERVE, ENFORCE }

            /** OFF, OBSERVE (solo registra) o ENFORCE (rechaza). Variable: AWS_S3_AUTHZ_MODE. */
            @NotNull
            private Mode mode = Mode.OBSERVE;

            /** Claim del token que debe coincidir con bucket_aws.application_id. Variable: AWS_S3_AUTHZ_APPLICATION_CLAIM. */
            @NotNull
            private String applicationClaim = "user_application_id";

            /** Los tokens de servicio (servidor a servidor) no se restringen por aplicativo. */
            private boolean serviceTokensBypass = true;
        }
    }
}
