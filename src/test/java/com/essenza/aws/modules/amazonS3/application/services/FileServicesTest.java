package com.essenza.aws.modules.amazonS3.application.services;

import com.essenza.aws.modules.amazonS3.application.output.repository.BucketAwsRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.DocumentBucketAwsRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.DocumentRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.FilesAmazonS3Repository;
import com.essenza.aws.modules.amazonS3.application.output.repository.S3ObjectRepository;
import com.essenza.aws.modules.amazonS3.application.output.repository.StoredObjectRegistry;
import com.essenza.aws.modules.amazonS3.application.output.storage.S3StorageGateway;
import com.essenza.aws.modules.amazonS3.domain.dto.bucketaws.BucketAwsDto;
import com.essenza.aws.modules.amazonS3.domain.dto.document.DocumentDto;
import com.essenza.aws.modules.amazonS3.domain.dto.document_bucket_aws.DocumentBucketAwsDto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.CreateFilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.FilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.LinkFilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.UpdateFileMetadataDto;
import com.essenza.aws.modules.amazonS3.domain.dto.files_amazons3.UpdateFilesAmazonS3Dto;
import com.essenza.aws.modules.amazonS3.domain.dto.s3object.S3ObjectDto;
import com.essenza.aws.modules.amazonS3.domain.exception.DuplicateContentException;
import com.essenza.aws.modules.amazonS3.domain.model.S3UploadResult;
import com.essenza.aws.shared.config.AwsProperties;
import com.essenza.aws.shared.exceptions.NotFoundException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.data.domain.Page;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;

import java.io.InputStream;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Servicios de archivos v1: subida, consulta y ciclo de vida (antes FilesAmazonS3ServiceImpl). */
class FileServicesTest {

    private static final String BUCKET = "essenza-correos";
    private static final long BUCKET_ID = 7L;

    private FilesAmazonS3Repository repository;
    private S3ObjectRepository s3ObjectRepository;
    private StoredObjectRegistry objectRegistry;
    private DocumentRepository documentRepository;
    private UploadContentValidator contentValidator;
    private BucketAwsRepository bucketCatalog;
    private DocumentBucketAwsRepository documentBucketRepository;
    private S3StorageGateway storageGateway;
    private FileUploadService uploads;
    private FileQueryService queries;
    private FileLifecycleService lifecycle;

    @BeforeEach
    void setUp() {
        repository = mock(FilesAmazonS3Repository.class);
        s3ObjectRepository = mock(S3ObjectRepository.class);
        bucketCatalog = mock(BucketAwsRepository.class);
        documentBucketRepository = mock(DocumentBucketAwsRepository.class);
        storageGateway = mock(S3StorageGateway.class);
        objectRegistry = mock(StoredObjectRegistry.class);
        AwsProperties properties = new AwsProperties();
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        // Política en modo observación sin llamador: registra, nunca bloquea (comportamiento por defecto).
        FileAccessPolicy policy = new FileAccessPolicy(Optional::empty, properties, meters);
        // Inspector de contenido simulado: devuelve el Content-Type declarado (los bytes de prueba no son reales).
        documentRepository = mock(DocumentRepository.class);
        contentValidator = new UploadContentValidator((in, name) -> "image/png", documentRepository, properties, meters);
        wire(policy, contentValidator, properties, meters);
        // Por defecto: sin políticas documento↔bucket y sin referencias previas.
        when(documentBucketRepository.findByBucketAwsId(anyLong(), any())).thenReturn(Page.empty());
        when(repository.findByS3ObjectId(anyLong())).thenReturn(List.of());
        // Bucket de las referencias de prueba (la autorización lo consulta); cada test puede sobrescribirlo.
        when(bucketCatalog.findById(BUCKET_ID)).thenReturn(Optional.of(
                BucketAwsDto.builder().id(BUCKET_ID).bucketName(BUCKET).build()));
    }

    // ------------------------------------------------------------------ upload

    @Test
    void subeConClaveBajoLaCarpetaYConservaElContrato() {
        registerBucket(BUCKET);
        when(s3ObjectRepository.findByBucketAwsIdAndContentHash(eq(BUCKET_ID), anyString()))
                .thenReturn(Optional.empty());
        when(storageGateway.upload(eq(BUCKET), anyString(), eq("image/png"), any(InputStream.class), eq(3L), anyString()))
                .thenAnswer(inv -> S3UploadResult.builder()
                        .key(inv.getArgument(1))
                        .eTag("\"e\"")
                        .url("https://" + BUCKET + ".s3.us-east-1.amazonaws.com/" + inv.getArgument(1))
                        .build());
        when(objectRegistry.registerNewObject(any(S3ObjectDto.class), any(CreateFilesAmazonS3Dto.class))).thenAnswer(inv -> {
            CreateFilesAmazonS3Dto meta = inv.getArgument(1);
            return FilesAmazonS3Dto.builder().id(99L).key(meta.getKey()).s3Url(meta.getS3Url())
                    .bucketAwsId(meta.getBucketAwsId()).s3ObjectId(50L)
                    .contentHash(meta.getContentHash()).build();
        });

        FilesAmazonS3Dto result = uploads.upload(png("6c1f0a2e-uuid.png"), BUCKET, "email/imagenes/2026/11", meta());

        assertThat(result.getId()).isEqualTo(99L);
        assertThat(result.getKey()).matches("email/imagenes/2026/11/[0-9a-f-]{36}\\.png");
        assertThat(result.getS3Url()).isEqualTo("https://" + BUCKET + ".s3.us-east-1.amazonaws.com/" + result.getKey());
        assertThat(result.getS3ObjectId()).isEqualTo(50L);
        assertThat(result.getContentHash()).matches("^[0-9a-f]{64}$");
    }

    @Test
    void subidaConContenidoExistenteSoloCreaReferenciaSinTocarS3() {
        registerBucket(BUCKET);
        S3ObjectDto existing = S3ObjectDto.builder()
                .id(50L).bucketAwsId(BUCKET_ID).objectKey("email/imagenes/2026/10/abc.png")
                .contentHash("a".repeat(64)).eTag("\"e\"").s3Url("https://x/abc.png").sizeBytes(3L).build();
        when(s3ObjectRepository.findByBucketAwsIdAndContentHash(eq(BUCKET_ID), anyString()))
                .thenReturn(Optional.of(existing));
        when(objectRegistry.addReference(eq(50L), any(CreateFilesAmazonS3Dto.class))).thenAnswer(inv -> {
            CreateFilesAmazonS3Dto meta = inv.getArgument(1);
            return Optional.of(FilesAmazonS3Dto.builder().id(100L).key(meta.getKey()).s3ObjectId(50L).build());
        });

        FilesAmazonS3Dto result = uploads.upload(png("cedula.png"), BUCKET, "email/imagenes/2026/11", meta());

        assertThat(result.getKey()).isEqualTo("email/imagenes/2026/10/abc.png");
        assertThat(result.getS3ObjectId()).isEqualTo(50L);
        verifyNoInteractions(storageGateway);
        verify(objectRegistry, never()).registerNewObject(any(), any());
    }

    @Test
    void siLaPersistenciaFallaBorraElObjetoDeS3() {
        registerBucket(BUCKET);
        when(storageGateway.upload(eq(BUCKET), anyString(), anyString(), any(InputStream.class), eq(3L), anyString()))
                .thenAnswer(inv -> S3UploadResult.builder()
                        .key(inv.getArgument(1)).eTag("\"e\"").url("u").build());
        when(objectRegistry.registerNewObject(any(), any())).thenThrow(new RuntimeException("db down"));

        assertThatThrownBy(() -> uploads.upload(png("a.png"), BUCKET, "email/imagenes", meta()))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("db down");

        // El objeto y la referencia se registran en una sola transacción: no queda fila huérfana
        // en s3_objects que una subida posterior pudiera deduplicar contra un objeto borrado.
        verify(storageGateway).delete(eq(BUCKET), anyString());
        verify(s3ObjectRepository, never()).save(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"../otro", "email\\imagenes", "email//imagenes", "email/imagenes\r\n"})
    void rechazaCarpetaInvalidaSinTocarS3(String carpeta) {
        assertThatThrownBy(() -> uploads.upload(png("a.png"), BUCKET, carpeta, meta()))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(storageGateway, repository, s3ObjectRepository, objectRegistry);
    }

    @Test
    void rechazaBucketQueNoCoincideConElRegistrado() {
        registerBucket("bucket-de-otro-proyecto");

        assertThatThrownBy(() -> uploads.upload(png("a.png"), BUCKET, "email/imagenes/2026/11", meta()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no corresponde al bucket_aws_id " + BUCKET_ID);

        verifyNoInteractions(storageGateway, repository, s3ObjectRepository, objectRegistry);
    }

    @Test
    void rechazaBucketAwsIdNoRegistrado() {
        when(bucketCatalog.findById(BUCKET_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> uploads.upload(png("a.png"), BUCKET, "email/imagenes/2026/11", meta()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no está registrado");

        verifyNoInteractions(storageGateway, repository, s3ObjectRepository, objectRegistry);
    }

    // ------------------------------------------------------------- presigned URL

    @Test
    void rechazaTtlMayorAlMaximoConfigurado() {
        when(bucketCatalog.findByBucketName(BUCKET)).thenReturn(Optional.of(
                BucketAwsDto.builder().id(BUCKET_ID).bucketName(BUCKET).build()));

        assertThatThrownBy(() -> queries.createPresignedGetUrl(BUCKET, "k.png", Duration.ofDays(30)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("TTL");

        verify(storageGateway, never()).createPresignedGetUrl(anyString(), anyString(), any());
    }

    @Test
    void rechazaDescargaDeBucketNoRegistrado() {
        when(bucketCatalog.findByBucketName("bucket-ajeno")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> queries.download("bucket-ajeno", "k.png"))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(storageGateway);
    }

    // ------------------------------------------------------------------ delete

    @Test
    void borrarClaveInexistenteLanzaNotFoundSinTocarS3() {
        when(repository.findByKeyAndBucketAwsId("email/imagenes/x.png", BUCKET_ID)).thenReturn(List.of());

        assertThatThrownBy(() -> lifecycle.deleteByKeyAndBucket("email/imagenes/x.png", BUCKET_ID))
                .isInstanceOf(NotFoundException.class);

        verify(storageGateway, never()).delete(anyString(), anyString());
        verify(repository, never()).deleteById(anyLong());
    }

    @Test
    void borrarEliminaReferenciasYElObjetoCuandoEsLaUltimaReferencia() {
        String key = "email/imagenes/2026/11/uuid.png";
        FilesAmazonS3Dto refA = FilesAmazonS3Dto.builder().id(5L).key(key).bucketAwsId(BUCKET_ID).s3ObjectId(50L).build();
        FilesAmazonS3Dto refB = FilesAmazonS3Dto.builder().id(6L).key(key).bucketAwsId(BUCKET_ID).s3ObjectId(50L).build();
        when(repository.findByKeyAndBucketAwsId(key, BUCKET_ID)).thenReturn(List.of(refA, refB));
        when(bucketCatalog.findById(BUCKET_ID)).thenReturn(Optional.of(
                BucketAwsDto.builder().id(BUCKET_ID).bucketName(BUCKET).build()));
        when(objectRegistry.releaseIfUnreferenced(50L)).thenReturn(Optional.of(
                S3ObjectDto.builder().id(50L).bucketAwsId(BUCKET_ID).objectKey(key).build()));

        FilesAmazonS3Dto result = lifecycle.deleteByKeyAndBucket(key, BUCKET_ID);

        assertThat(result.getKey()).isEqualTo(key);
        verify(repository).deleteById(5L);
        verify(repository).deleteById(6L);
        verify(objectRegistry, times(1)).releaseIfUnreferenced(50L);
        verify(storageGateway).delete(BUCKET, key);
    }

    @Test
    void borrarPorClaveConservaElObjetoSiOtroProyectoLoTieneVinculado() {
        String key = "email/imagenes/2026/11/uuid.png";
        FilesAmazonS3Dto ref = FilesAmazonS3Dto.builder().id(5L).key(key).bucketAwsId(BUCKET_ID).s3ObjectId(50L).build();
        when(repository.findByKeyAndBucketAwsId(key, BUCKET_ID)).thenReturn(List.of(ref));
        when(bucketCatalog.findById(BUCKET_ID)).thenReturn(Optional.of(
                BucketAwsDto.builder().id(BUCKET_ID).bucketName(BUCKET).build()));
        // Queda una referencia en otro bucket_aws_id con la misma clave: el registro no libera el objeto.
        when(objectRegistry.releaseIfUnreferenced(50L)).thenReturn(Optional.empty());

        lifecycle.deleteByKeyAndBucket(key, BUCKET_ID);

        verify(repository).deleteById(5L);
        verify(storageGateway, never()).delete(anyString(), anyString());
        verify(s3ObjectRepository, never()).deleteById(anyLong());
    }

    @Test
    void borrarPorClaveDeFilasHistoricasSinObjetoBorraLaClaveEnS3() {
        String key = "legacy/uuid.pdf";
        when(repository.findByKeyAndBucketAwsId(key, BUCKET_ID)).thenReturn(List.of(
                FilesAmazonS3Dto.builder().id(5L).key(key).bucketAwsId(BUCKET_ID).build()));
        when(bucketCatalog.findById(BUCKET_ID)).thenReturn(Optional.of(
                BucketAwsDto.builder().id(BUCKET_ID).bucketName(BUCKET).build()));

        lifecycle.deleteByKeyAndBucket(key, BUCKET_ID);

        verify(storageGateway).delete(BUCKET, key);
        verify(objectRegistry, never()).releaseIfUnreferenced(anyLong());
    }

    @Test
    void deleteByIdLiberaElObjetoSoloSinQuedanReferencias() {
        FilesAmazonS3Dto file = FilesAmazonS3Dto.builder().id(5L).key("k.png").bucketAwsId(BUCKET_ID).s3ObjectId(50L).build();
        when(repository.findById(5L)).thenReturn(Optional.of(file));
        when(repository.deleteById(5L)).thenReturn(true);
        when(objectRegistry.releaseIfUnreferenced(50L)).thenReturn(Optional.of(
                S3ObjectDto.builder().id(50L).bucketAwsId(BUCKET_ID).objectKey("k.png").build()));
        when(bucketCatalog.findById(BUCKET_ID)).thenReturn(Optional.of(
                BucketAwsDto.builder().id(BUCKET_ID).bucketName(BUCKET).build()));

        assertThat(lifecycle.deleteById(5L)).isTrue();

        verify(storageGateway).delete(BUCKET, "k.png");
    }

    @Test
    void deleteByIdConservaElObjetoSiHayOtrasReferencias() {
        FilesAmazonS3Dto file = FilesAmazonS3Dto.builder().id(5L).key("k.png").bucketAwsId(BUCKET_ID).s3ObjectId(50L).build();
        when(repository.findById(5L)).thenReturn(Optional.of(file));
        when(repository.deleteById(5L)).thenReturn(true);
        when(bucketCatalog.findById(BUCKET_ID)).thenReturn(Optional.of(
                BucketAwsDto.builder().id(BUCKET_ID).bucketName(BUCKET).build()));
        when(objectRegistry.releaseIfUnreferenced(50L)).thenReturn(Optional.empty());

        assertThat(lifecycle.deleteById(5L)).isTrue();

        verify(storageGateway, never()).delete(anyString(), anyString());
    }

    // ------------------------------------------------------- concurrencia (dedup)

    @Test
    void subidaConcurrenteDelMismoContenidoReutilizaElObjetoGanadorYBorraElPropio() {
        registerBucket(BUCKET);
        S3ObjectDto winner = S3ObjectDto.builder()
                .id(60L).bucketAwsId(BUCKET_ID).objectKey("email/imagenes/ganador.png")
                .contentHash("b".repeat(64)).sizeBytes(3L).build();
        // 1.a búsqueda: aún no existe. 2.a (tras el conflicto): ya existe el del ganador.
        when(s3ObjectRepository.findByBucketAwsIdAndContentHash(eq(BUCKET_ID), anyString()))
                .thenReturn(Optional.empty(), Optional.of(winner));
        when(storageGateway.upload(eq(BUCKET), anyString(), anyString(), any(InputStream.class), eq(3L), anyString()))
                .thenAnswer(inv -> S3UploadResult.builder().key(inv.getArgument(1)).eTag("\"e\"").url("u").build());
        when(objectRegistry.registerNewObject(any(), any()))
                .thenThrow(new DuplicateContentException(BUCKET_ID, "b".repeat(64), new RuntimeException("uk")));
        when(objectRegistry.addReference(eq(60L), any())).thenReturn(Optional.of(
                FilesAmazonS3Dto.builder().id(101L).key("email/imagenes/ganador.png").s3ObjectId(60L).build()));

        FilesAmazonS3Dto result = uploads.upload(png("a.png"), BUCKET, "email/imagenes", meta());

        assertThat(result.getS3ObjectId()).isEqualTo(60L);
        ArgumentCaptor<String> uploadedKey = ArgumentCaptor.forClass(String.class);
        verify(storageGateway).upload(eq(BUCKET), uploadedKey.capture(), anyString(), any(InputStream.class), eq(3L), anyString());
        verify(storageGateway).delete(BUCKET, uploadedKey.getValue());
    }

    @Test
    void siElObjetoDeduplicadoSeLiberoAntesDelBloqueoSeSubeDeNuevo() {
        registerBucket(BUCKET);
        when(s3ObjectRepository.findByBucketAwsIdAndContentHash(eq(BUCKET_ID), anyString()))
                .thenReturn(Optional.of(S3ObjectDto.builder().id(50L).bucketAwsId(BUCKET_ID).objectKey("viejo.png").build()));
        when(objectRegistry.addReference(eq(50L), any())).thenReturn(Optional.empty());
        when(storageGateway.upload(eq(BUCKET), anyString(), anyString(), any(InputStream.class), eq(3L), anyString()))
                .thenAnswer(inv -> S3UploadResult.builder().key(inv.getArgument(1)).eTag("\"e\"").url("u").build());
        when(objectRegistry.registerNewObject(any(), any())).thenAnswer(inv -> {
            CreateFilesAmazonS3Dto meta = inv.getArgument(1);
            return FilesAmazonS3Dto.builder().id(102L).key(meta.getKey()).s3ObjectId(70L).build();
        });

        FilesAmazonS3Dto result = uploads.upload(png("a.png"), BUCKET, "email/imagenes", meta());

        assertThat(result.getS3ObjectId()).isEqualTo(70L);
        assertThat(result.getKey()).startsWith("email/imagenes/").isNotEqualTo("viejo.png");
    }

    @Test
    void extensionConRutaNoSeInyectaEnLaClave() {
        registerBucket(BUCKET);
        when(s3ObjectRepository.findByBucketAwsIdAndContentHash(eq(BUCKET_ID), anyString())).thenReturn(Optional.empty());
        when(storageGateway.upload(eq(BUCKET), anyString(), anyString(), any(InputStream.class), eq(3L), anyString()))
                .thenAnswer(inv -> S3UploadResult.builder().key(inv.getArgument(1)).eTag("\"e\"").url("u").build());
        when(objectRegistry.registerNewObject(any(), any())).thenAnswer(inv -> {
            CreateFilesAmazonS3Dto meta = inv.getArgument(1);
            return FilesAmazonS3Dto.builder().id(1L).key(meta.getKey()).build();
        });

        FilesAmazonS3Dto result = uploads.upload(png("a.b/../../c"), BUCKET, "docs", meta());

        assertThat(result.getKey()).matches("docs/[0-9a-f-]{36}\\.bin");
    }

    // ------------------------------------------------------- metadatos (P3)

    @Test
    void actualizarMetadatosSoloEnviaCamposDeNegocio() {
        when(repository.findById(5L)).thenReturn(Optional.of(
                FilesAmazonS3Dto.builder().id(5L).key("k.png").bucketAwsId(BUCKET_ID).s3ObjectId(50L).build()));
        when(bucketCatalog.findById(BUCKET_ID)).thenReturn(Optional.of(
                BucketAwsDto.builder().id(BUCKET_ID).bucketName(BUCKET).build()));
        when(repository.update(eq(5L), any())).thenReturn(FilesAmazonS3Dto.builder().id(5L).build());

        lifecycle.update(5L, UpdateFileMetadataDto.builder().documentId(3).reference(9).parentId(4L).build());

        ArgumentCaptor<UpdateFilesAmazonS3Dto> sent = ArgumentCaptor.forClass(UpdateFilesAmazonS3Dto.class);
        verify(repository).update(eq(5L), sent.capture());
        assertThat(sent.getValue().getDocumentId()).isEqualTo(3);
        assertThat(sent.getValue().getReference()).isEqualTo(9);
        assertThat(sent.getValue().getParentId()).isEqualTo(4L);
        assertThat(sent.getValue().getKey()).isNull();
        assertThat(sent.getValue().getS3ObjectId()).isNull();
        assertThat(sent.getValue().getBucketAwsId()).isNull();
        assertThat(sent.getValue().getContentHash()).isNull();
        assertThat(sent.getValue().getS3Url()).isNull();
    }

    // ------------------------------------------------------------------- link

    @Test
    void vincularCreaReferenciaEnOtroBucketSinTocarS3() {
        FilesAmazonS3Dto source = FilesAmazonS3Dto.builder()
                .id(5L).key("email/imagenes/abc.png").fileName("abc.png").eTag("\"e\"")
                .s3Url("https://x/abc.png").bucketAwsId(BUCKET_ID).s3ObjectId(50L)
                .contentHash("a".repeat(64)).sizeBytes(3L).documentId(7).build();
        when(repository.findById(5L)).thenReturn(Optional.of(source));
        when(bucketCatalog.findById(99L)).thenReturn(Optional.of(
                BucketAwsDto.builder().id(99L).bucketName("essenza-subsidio").build()));
        when(bucketCatalog.findById(BUCKET_ID)).thenReturn(Optional.of(
                BucketAwsDto.builder().id(BUCKET_ID).bucketName(BUCKET).build()));
        when(objectRegistry.addReference(eq(50L), any(CreateFilesAmazonS3Dto.class))).thenAnswer(inv -> {
            CreateFilesAmazonS3Dto meta = inv.getArgument(1);
            return Optional.of(FilesAmazonS3Dto.builder().id(101L).key(meta.getKey())
                    .bucketAwsId(meta.getBucketAwsId()).s3ObjectId(50L)
                    .documentId(meta.getDocumentId()).build());
        });

        FilesAmazonS3Dto linked = lifecycle.link(5L, 99L, LinkFilesAmazonS3Dto.builder().documentId(7).parentId(42L).build());

        assertThat(linked.getBucketAwsId()).isEqualTo(99L);
        assertThat(linked.getS3ObjectId()).isEqualTo(50L);
        assertThat(linked.getKey()).isEqualTo("email/imagenes/abc.png");
        verifyNoInteractions(storageGateway);
    }

    @Test
    void vincularRechazaBucketDestinoNoRegistrado() {
        when(repository.findById(5L)).thenReturn(Optional.of(
                FilesAmazonS3Dto.builder().id(5L).key("k.png").bucketAwsId(BUCKET_ID).build()));
        when(bucketCatalog.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> lifecycle.link(5L, 99L, new LinkFilesAmazonS3Dto()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no está registrado");

        verify(repository, never()).create(any());
    }

    @Test
    void vincularArchivoInexistenteLanzaNotFound() {
        when(repository.findById(5L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> lifecycle.link(5L, 99L, new LinkFilesAmazonS3Dto()))
                .isInstanceOf(NotFoundException.class);

        verify(repository, never()).create(any());
    }

    @Test
    void vincularEsIdempotentePorBucketDestino() {
        FilesAmazonS3Dto existing = FilesAmazonS3Dto.builder()
                .id(77L).bucketAwsId(99L).s3ObjectId(50L).key("k.png").build();
        when(repository.findById(5L)).thenReturn(Optional.of(
                FilesAmazonS3Dto.builder().id(5L).key("k.png").bucketAwsId(BUCKET_ID).s3ObjectId(50L).build()));
        when(bucketCatalog.findById(99L)).thenReturn(Optional.of(
                BucketAwsDto.builder().id(99L).bucketName("essenza-subsidio").build()));
        when(repository.findByS3ObjectId(50L)).thenReturn(List.of(existing));

        FilesAmazonS3Dto linked = lifecycle.link(5L, 99L, new LinkFilesAmazonS3Dto());

        assertThat(linked.getId()).isEqualTo(77L);
        verify(repository, never()).create(any());
    }

    // ---------------------------------------------------------------- policy

    @Test
    void subidaRechazaDocumentoNoHabilitadoParaElBucket() {
        registerBucket(BUCKET);
        when(documentBucketRepository.findByBucketAwsId(eq(BUCKET_ID), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(mock(DocumentBucketAwsDto.class))));
        when(documentBucketRepository.findById(7, BUCKET_ID)).thenReturn(Optional.empty());

        CreateFilesAmazonS3Dto meta = meta();
        meta.setDocumentId(7);
        assertThatThrownBy(() -> uploads.upload(png("cedula.png"), BUCKET, "docs", meta))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no está habilitado");

        verifyNoInteractions(storageGateway);
        verify(repository, never()).create(any());
    }

    @Test
    void vincularRechazaDocumentoNoHabilitadoParaElBucketDestino() {
        when(repository.findById(5L)).thenReturn(Optional.of(
                FilesAmazonS3Dto.builder().id(5L).key("k.png").bucketAwsId(BUCKET_ID).s3ObjectId(50L).build()));
        when(bucketCatalog.findById(99L)).thenReturn(Optional.of(
                BucketAwsDto.builder().id(99L).bucketName("essenza-subsidio").build()));
        when(documentBucketRepository.findByBucketAwsId(eq(99L), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(mock(DocumentBucketAwsDto.class))));
        when(documentBucketRepository.findById(7, 99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> lifecycle.link(5L, 99L, LinkFilesAmazonS3Dto.builder().documentId(7).build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no está habilitado");

        verify(repository, never()).create(any());
    }

    // ------------------------------------------------- validación de contenido (fase 2)

    @Test
    void subidaRechazaEjecutableDetectadoPorContenidoSinTocarS3() {
        registerBucket(BUCKET);
        UploadContentValidator exeValidator = new UploadContentValidator(
                (in, name) -> "application/x-msdownload", documentRepository, new AwsProperties(), new SimpleMeterRegistry());
        wire(new FileAccessPolicy(Optional::empty, new AwsProperties(), new SimpleMeterRegistry()),
                exeValidator, new AwsProperties(), new SimpleMeterRegistry());

        // El nombre dice .png, pero el contenido es un ejecutable.
        assertThatThrownBy(() -> uploads.upload(png("foto.png"), BUCKET, "docs", meta()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no permitido");

        verifyNoInteractions(storageGateway, objectRegistry);
    }

    @Test
    void subidaRechazaTipoNoPermitidoPorElTipoDocumental() {
        registerBucket(BUCKET);
        when(documentRepository.findById(7)).thenReturn(Optional.of(
                DocumentDto.builder().allowedMimeTypes("application/pdf, image/jpeg").build()));
        CreateFilesAmazonS3Dto meta = meta();
        meta.setDocumentId(7);

        assertThatThrownBy(() -> uploads.upload(png("cedula.png"), BUCKET, "docs", meta))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("image/png no está permitido");

        verifyNoInteractions(storageGateway, objectRegistry);
    }

    @Test
    void subidaAceptaComodinDeTipoYRechazaArchivoMasGrandeQueElMaximo() {
        registerBucket(BUCKET);
        when(documentRepository.findById(7)).thenReturn(Optional.of(
                DocumentDto.builder().allowedMimeTypes("image/*").maxSizeBytes(2L).build()));
        CreateFilesAmazonS3Dto meta = meta();
        meta.setDocumentId(7);

        // image/png cumple "image/*", pero 3 bytes superan el máximo de 2.
        assertThatThrownBy(() -> uploads.upload(png("cedula.png"), BUCKET, "docs", meta))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tamaño máximo");
    }

    @Test
    void subidaEnviaElHashAS3ParaVerificarIntegridad() {
        registerBucket(BUCKET);
        when(s3ObjectRepository.findByBucketAwsIdAndContentHash(eq(BUCKET_ID), anyString())).thenReturn(Optional.empty());
        when(storageGateway.upload(eq(BUCKET), anyString(), eq("image/png"), any(InputStream.class), eq(3L), anyString()))
                .thenAnswer(inv -> S3UploadResult.builder().key(inv.getArgument(1)).eTag("\"e\"").url("u").build());
        when(objectRegistry.registerNewObject(any(), any())).thenAnswer(inv -> {
            CreateFilesAmazonS3Dto m = inv.getArgument(1);
            return FilesAmazonS3Dto.builder().id(1L).key(m.getKey()).contentHash(m.getContentHash()).build();
        });

        FilesAmazonS3Dto result = uploads.upload(png("a.png"), BUCKET, "docs", meta());

        verify(storageGateway).upload(eq(BUCKET), anyString(), eq("image/png"), any(InputStream.class), eq(3L),
                eq(result.getContentHash()));
        // SHA-256 de los bytes {1, 2, 3}.
        assertThat(result.getContentHash()).isEqualTo("039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81");
    }

    // ----------------------------------------------------------------- helpers

    /** Arma los tres servicios con la lógica compartida, como lo hace Spring. */
    private void wire(FileAccessPolicy policy, UploadContentValidator validator, AwsProperties properties,
                      SimpleMeterRegistry meters) {
        FileServiceSupport support = new FileServiceSupport(repository, s3ObjectRepository, objectRegistry, bucketCatalog,
                documentBucketRepository, storageGateway, policy, properties, meters);
        uploads = new FileUploadService(support, repository, s3ObjectRepository, objectRegistry, storageGateway,
                policy, validator, meters);
        queries = new FileQueryService(support, repository, s3ObjectRepository, bucketCatalog, storageGateway,
                policy, meters);
        lifecycle = new FileLifecycleService(support, repository, objectRegistry, bucketCatalog, storageGateway,
                policy, meters);
    }

    private void registerBucket(String bucketName) {
        when(bucketCatalog.findById(anyLong())).thenReturn(Optional.of(
                BucketAwsDto.builder().id(BUCKET_ID).bucketName(bucketName).bucketFolder("email/imagenes").build()));
    }

    private static CreateFilesAmazonS3Dto meta() {
        return CreateFilesAmazonS3Dto.builder().bucketAwsId(BUCKET_ID).build();
    }

    private static MockMultipartFile png(String name) {
        return new MockMultipartFile("file", name, "image/png", new byte[]{1, 2, 3});
    }
}
