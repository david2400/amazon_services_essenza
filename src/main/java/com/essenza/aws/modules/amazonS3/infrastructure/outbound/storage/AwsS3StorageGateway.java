package com.essenza.aws.modules.amazonS3.infrastructure.outbound.storage;

import com.essenza.aws.modules.amazonS3.application.output.storage.S3StorageGateway;
import com.essenza.aws.modules.amazonS3.domain.model.PresignedPart;
import com.essenza.aws.modules.amazonS3.domain.model.PresignedUpload;
import com.essenza.aws.modules.amazonS3.domain.model.UploadedPart;
import com.essenza.aws.modules.amazonS3.domain.model.S3ObjectStream;
import com.essenza.aws.modules.amazonS3.domain.model.StoredObjectInfo;
import com.essenza.aws.modules.amazonS3.domain.model.StoredObjectSummary;
import com.essenza.aws.modules.amazonS3.domain.model.S3UploadResult;
import com.essenza.aws.shared.config.AwsProperties;
import com.essenza.aws.shared.exceptions.AwsServiceException;
import com.essenza.aws.shared.exceptions.NotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchUploadException;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedUploadPartRequest;
import software.amazon.awssdk.services.s3.presigner.model.UploadPartPresignRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.ChecksumAlgorithm;
import software.amazon.awssdk.services.s3.model.ChecksumMode;
import software.amazon.awssdk.services.s3.model.GetObjectTaggingRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.model.Tag;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.ServerSideEncryption;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import java.io.InputStream;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@Slf4j
@Component
public class AwsS3StorageGateway implements S3StorageGateway {

    private final S3Client s3Client;
    private final S3Presigner s3Presigner;
    private final AwsProperties awsProperties;
    private final S3ObjectHeadersPolicy headersPolicy;

    public AwsS3StorageGateway(S3Client s3Client, S3Presigner s3Presigner, AwsProperties awsProperties) {
        this.s3Client = s3Client;
        this.s3Presigner = s3Presigner;
        this.awsProperties = awsProperties;
        this.headersPolicy = new S3ObjectHeadersPolicy(awsProperties.getS3());
    }

    @Override
    public S3UploadResult upload(String bucket,
                                 String key,
                                 String contentType,
                                 InputStream content,
                                 long contentLength,
                                 String sha256Hex) {
        try {
            PutObjectRequest.Builder request = PutObjectRequest.builder()
                    .bucket(bucket)
                    .key(key)
                    .contentType(headersPolicy.resolveContentType(key, contentType));

            // Solo para prefijos públicos (p. ej. email/imagenes/): el resto de objetos no cambia.
            String cacheControl = headersPolicy.cacheControlFor(key);
            if (cacheControl != null) {
                request.cacheControl(cacheControl);
            }
            String contentDisposition = headersPolicy.contentDispositionFor(key);
            if (contentDisposition != null) {
                request.contentDisposition(contentDisposition);
            }

            // Integridad extremo a extremo: S3 recalcula el SHA-256 y rechaza la subida si no coincide.
            if (sha256Hex != null && !sha256Hex.isBlank()) {
                request.checksumAlgorithm(ChecksumAlgorithm.SHA256)
                        .checksumSHA256(Base64.getEncoder().encodeToString(HexFormat.of().parseHex(sha256Hex)));
            }

            // SSE-KMS con llave propia (opcional). Bucket Key reduce las llamadas a KMS y su costo.
            String kmsKeyId = awsProperties.getS3().getKmsKeyId();
            if (kmsKeyId != null && !kmsKeyId.isBlank()) {
                request.serverSideEncryption(ServerSideEncryption.AWS_KMS)
                        .ssekmsKeyId(kmsKeyId.trim())
                        .bucketKeyEnabled(true);
            }

            var response = s3Client.putObject(request.build(), RequestBody.fromInputStream(content, contentLength));

            return S3UploadResult.builder()
                    .key(key)
                    .eTag(response.eTag())
                    .url(S3ObjectUrlBuilder.build(bucket, awsProperties.getRegion(), key))
                    .build();
        } catch (Exception e) {
            throw translate("Failed to upload file to S3", e);
        }
    }

    @Override
    public S3ObjectStream download(String bucket, String key) {
        try {
            GetObjectRequest request = GetObjectRequest.builder()
                    .bucket(bucket)
                    .key(key)
                    .build();
            ResponseInputStream<GetObjectResponse> response = s3Client.getObject(request);
            GetObjectResponse metadata = response.response();

            return S3ObjectStream.builder()
                    .inputStream(response)
                    .contentLength(metadata.contentLength())
                    .contentType(metadata.contentType())
                    .metadata(metadata.metadata() == null ? Map.of() : Map.copyOf(metadata.metadata()))
                    .build();
        } catch (NoSuchKeyException e) {
            throw new NotFoundException("El archivo no existe en Amazon S3: " + key);
        } catch (Exception e) {
            throw translate("Failed to download file from S3", e);
        }
    }

    @Override
    public void delete(String bucket, String key) {
        try {
            s3Client.deleteObject(DeleteObjectRequest.builder()
                    .bucket(bucket)
                    .key(key)
                    .build());
        } catch (Exception e) {
            throw translate("Failed to delete object from S3", e);
        }
    }

    @Override
    public String createPresignedGetUrl(String bucket, String key, Duration ttl) {
        try {
            return s3Presigner.presignGetObject(GetObjectPresignRequest.builder()
                            .signatureDuration(ttl)
                            .getObjectRequest(GetObjectRequest.builder()
                                    .bucket(bucket)
                                    .key(key)
                                    .build())
                            .build())
                    .url()
                    .toExternalForm();
        } catch (Exception e) {
            throw translate("Failed to create presigned URL", e);
        }
    }

    /** Traduce errores del SDK a {@link AwsServiceException} conservando el código de error de AWS. */
    @Override
    public PresignedUpload presignPut(String bucket, String key, String contentType, long contentLength,
                                      String sha256Hex, Duration ttl) {
        try {
            PutObjectRequest.Builder put = PutObjectRequest.builder()
                    .bucket(bucket)
                    .key(key)
                    .contentType(headersPolicy.resolveContentType(key, contentType))
                    .contentLength(contentLength)
                    .checksumSHA256(Base64.getEncoder().encodeToString(HexFormat.of().parseHex(sha256Hex)));
            String cacheControl = headersPolicy.cacheControlFor(key);
            if (cacheControl != null) {
                put.cacheControl(cacheControl);
            }
            String kmsKeyId = awsProperties.getS3().getKmsKeyId();
            if (kmsKeyId != null && !kmsKeyId.isBlank()) {
                put.serverSideEncryption(ServerSideEncryption.AWS_KMS)
                        .ssekmsKeyId(kmsKeyId.trim())
                        .bucketKeyEnabled(true);
            }
            PresignedPutObjectRequest presigned = s3Presigner.presignPutObject(PutObjectPresignRequest.builder()
                    .signatureDuration(ttl)
                    .putObjectRequest(put.build())
                    .build());
            // "host" lo pone el cliente HTTP; el resto son cabeceras firmadas que el cliente debe enviar.
            Map<String, java.util.List<String>> headers = presigned.signedHeaders().entrySet().stream()
                    .filter(entry -> !"host".equalsIgnoreCase(entry.getKey()))
                    .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
            return new PresignedUpload(presigned.url().toExternalForm(), headers, presigned.expiration());
        } catch (Exception e) {
            throw translate("Failed to create presigned upload URL", e);
        }
    }

    @Override
    public String createMultipartUpload(String bucket, String key, String contentType) {
        try {
            CreateMultipartUploadRequest.Builder request = CreateMultipartUploadRequest.builder()
                    .bucket(bucket)
                    .key(key)
                    .contentType(headersPolicy.resolveContentType(key, contentType));
            String cacheControl = headersPolicy.cacheControlFor(key);
            if (cacheControl != null) {
                request.cacheControl(cacheControl);
            }
            String kmsKeyId = awsProperties.getS3().getKmsKeyId();
            if (kmsKeyId != null && !kmsKeyId.isBlank()) {
                request.serverSideEncryption(ServerSideEncryption.AWS_KMS)
                        .ssekmsKeyId(kmsKeyId.trim())
                        .bucketKeyEnabled(true);
            }
            return s3Client.createMultipartUpload(request.build()).uploadId();
        } catch (Exception e) {
            throw translate("Failed to start multipart upload in S3", e);
        }
    }

    @Override
    public List<PresignedPart> presignUploadParts(String bucket, String key, String uploadId, int partCount, Duration ttl) {
        try {
            List<PresignedPart> parts = new ArrayList<>(partCount);
            for (int partNumber = 1; partNumber <= partCount; partNumber++) {
                PresignedUploadPartRequest presigned = s3Presigner.presignUploadPart(UploadPartPresignRequest.builder()
                        .signatureDuration(ttl)
                        .uploadPartRequest(UploadPartRequest.builder()
                                .bucket(bucket)
                                .key(key)
                                .uploadId(uploadId)
                                .partNumber(partNumber)
                                .build())
                        .build());
                parts.add(new PresignedPart(partNumber, presigned.url().toExternalForm()));
            }
            return parts;
        } catch (Exception e) {
            throw translate("Failed to create presigned part URLs", e);
        }
    }

    @Override
    public void completeMultipartUpload(String bucket, String key, String uploadId, List<UploadedPart> parts) {
        try {
            s3Client.completeMultipartUpload(CompleteMultipartUploadRequest.builder()
                    .bucket(bucket)
                    .key(key)
                    .uploadId(uploadId)
                    .multipartUpload(CompletedMultipartUpload.builder()
                            .parts(parts.stream()
                                    .map(part -> CompletedPart.builder().partNumber(part.partNumber()).eTag(part.eTag()).build())
                                    .toList())
                            .build())
                    .build());
        } catch (S3Exception e) {
            // InvalidPart / InvalidPartOrder / EntityTooSmall: el cliente mandó partes que no corresponden.
            String code = e.awsErrorDetails() != null ? e.awsErrorDetails().errorCode() : null;
            if (code != null && (code.startsWith("InvalidPart") || "EntityTooSmall".equals(code))) {
                throw new IllegalArgumentException("Las partes de la carga no son válidas (" + code + ")");
            }
            throw translate("Failed to complete multipart upload in S3", e);
        } catch (Exception e) {
            throw translate("Failed to complete multipart upload in S3", e);
        }
    }

    @Override
    public void abortMultipartUpload(String bucket, String key, String uploadId) {
        try {
            s3Client.abortMultipartUpload(AbortMultipartUploadRequest.builder()
                    .bucket(bucket)
                    .key(key)
                    .uploadId(uploadId)
                    .build());
        } catch (NoSuchUploadException e) {
            // Ya completada o abortada.
        } catch (Exception e) {
            throw translate("Failed to abort multipart upload in S3", e);
        }
    }

    @Override
    public String sha256Hex(String bucket, String key) {
        try (ResponseInputStream<GetObjectResponse> in = s3Client.getObject(GetObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .build())) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[1024 * 1024];
            for (int read; (read = in.read(buffer)) != -1; ) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception e) {
            throw translate("Failed to read object from S3", e);
        }
    }

    @Override
    public Optional<StoredObjectInfo> head(String bucket, String key) {
        try {
            HeadObjectResponse response = s3Client.headObject(HeadObjectRequest.builder()
                    .bucket(bucket)
                    .key(key)
                    .checksumMode(ChecksumMode.ENABLED)
                    .build());
            return Optional.of(new StoredObjectInfo(response.contentLength(), response.checksumSHA256(),
                    response.eTag(), response.contentType()));
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                return Optional.empty();
            }
            throw translate("Failed to read object metadata from S3", e);
        } catch (Exception e) {
            throw translate("Failed to read object metadata from S3", e);
        }
    }

    @Override
    public byte[] readPrefix(String bucket, String key, int maxBytes) {
        try {
            return s3Client.getObjectAsBytes(GetObjectRequest.builder()
                            .bucket(bucket)
                            .key(key)
                            .range("bytes=0-" + (maxBytes - 1))
                            .build())
                    .asByteArray();
        } catch (NoSuchKeyException e) {
            throw new NotFoundException("El archivo no existe en Amazon S3: " + key);
        } catch (Exception e) {
            throw translate("Failed to read object from S3", e);
        }
    }

    @Override
    public List<StoredObjectSummary> list(String bucket, String prefix, int maxKeys) {
        try {
            List<StoredObjectSummary> result = new ArrayList<>();
            String token = null;
            do {
                ListObjectsV2Response page = s3Client.listObjectsV2(ListObjectsV2Request.builder()
                        .bucket(bucket)
                        .prefix(prefix == null || prefix.isBlank() ? null : prefix)
                        .continuationToken(token)
                        .maxKeys(Math.min(1000, maxKeys - result.size()))
                        .build());
                for (S3Object object : page.contents()) {
                    result.add(new StoredObjectSummary(object.key(), object.size(), object.lastModified()));
                }
                token = Boolean.TRUE.equals(page.isTruncated()) ? page.nextContinuationToken() : null;
            } while (token != null && result.size() < maxKeys);
            return result;
        } catch (Exception e) {
            throw translate("Failed to list objects in S3", e);
        }
    }

    @Override
    public Map<String, String> tags(String bucket, String key) {
        try {
            return s3Client.getObjectTagging(GetObjectTaggingRequest.builder().bucket(bucket).key(key).build())
                    .tagSet().stream()
                    .collect(Collectors.toMap(Tag::key, Tag::value, (a, b) -> b));
        } catch (NoSuchKeyException e) {
            throw new NotFoundException("El archivo no existe en Amazon S3: " + key);
        } catch (Exception e) {
            throw translate("Failed to read object tags from S3", e);
        }
    }

    private AwsServiceException translate(String message, Exception e) {
        if (e instanceof S3Exception s3Exception && s3Exception.awsErrorDetails() != null) {
            String code = s3Exception.awsErrorDetails().errorCode();
            log.error("S3 error [{}]: {}", code, s3Exception.awsErrorDetails().errorMessage());
            return new AwsServiceException(message, code, e);
        }
        log.error("S3 error: {}", e.getMessage(), e);
        return new AwsServiceException(message, "S3_ERROR", e);
    }
}
