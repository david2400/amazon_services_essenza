package com.essenza.aws.modules.amazonS3.application.services;

import com.essenza.aws.modules.amazonS3.domain.dto.bucketaws.BucketAwsDto;
import com.essenza.aws.modules.amazonS3.domain.model.Caller;
import com.essenza.aws.shared.config.AwsProperties;
import com.essenza.aws.shared.exceptions.NotFoundException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FileAccessPolicyTest {

    private static final BucketAwsDto BUCKET_APP_10 = BucketAwsDto.builder().id(7L).applicationId(10).bucketName("b").build();

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    @Test
    void enModoObservacionNoBloqueaPeroCuentaElRechazo() {
        FileAccessPolicy policy = policy(AwsProperties.S3.Authorization.Mode.OBSERVE, user("99"));

        assertThatCode(() -> policy.checkBucket(BUCKET_APP_10, "download")).doesNotThrowAnyException();

        assertThat(meters.counter(FileAccessPolicy.DENIED_METRIC, "mode", "observe", "operation", "download").count())
                .isEqualTo(1.0);
    }

    @Test
    void enModoEnforceRechazaBucketDeOtroAplicativoCon404() {
        FileAccessPolicy policy = policy(AwsProperties.S3.Authorization.Mode.ENFORCE, user("99"));

        assertThatThrownBy(() -> policy.checkBucket(BUCKET_APP_10, "download"))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void enModoEnforcePermiteElBucketDelMismoAplicativo() {
        FileAccessPolicy policy = policy(AwsProperties.S3.Authorization.Mode.ENFORCE, user("10"));

        assertThatCode(() -> policy.checkBucket(BUCKET_APP_10, "download")).doesNotThrowAnyException();
    }

    @Test
    void enModoEnforceRechazaPeticionesSinToken() {
        FileAccessPolicy policy = policy(AwsProperties.S3.Authorization.Mode.ENFORCE, Optional.empty());

        assertThatThrownBy(() -> policy.checkBucket(BUCKET_APP_10, "upload"))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void losTokensDeServicioNoSeRestringen() {
        Optional<Caller> service = Optional.of(new Caller("notificacion", true, Map.of()));
        FileAccessPolicy policy = policy(AwsProperties.S3.Authorization.Mode.ENFORCE, service);

        assertThatCode(() -> policy.checkBucket(BUCKET_APP_10, "upload")).doesNotThrowAnyException();
        assertThatCode(() -> policy.checkUnscopedListing("list-all")).doesNotThrowAnyException();
    }

    @Test
    void enModoEnforceUnListadoSinBucketResponde400() {
        FileAccessPolicy policy = policy(AwsProperties.S3.Authorization.Mode.ENFORCE, user("10"));

        assertThatThrownBy(() -> policy.checkUnscopedListing("list-all"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("bucket_aws_id");
    }

    @Test
    void desactivadaNoEvaluaNada() {
        FileAccessPolicy policy = policy(AwsProperties.S3.Authorization.Mode.OFF, Optional.empty());

        assertThatCode(() -> policy.checkBucket(BUCKET_APP_10, "delete")).doesNotThrowAnyException();
        assertThat(meters.find(FileAccessPolicy.DENIED_METRIC).counters()).isEmpty();
    }

    private FileAccessPolicy policy(AwsProperties.S3.Authorization.Mode mode, Optional<Caller> caller) {
        AwsProperties properties = new AwsProperties();
        properties.getS3().getAuthorization().setMode(mode);
        return new FileAccessPolicy(() -> caller, properties, meters);
    }

    private static Optional<Caller> user(String userApplicationId) {
        return Optional.of(new Caller("ana", false, Map.of("user_application_id", userApplicationId)));
    }
}
