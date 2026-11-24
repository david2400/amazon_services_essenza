package com.essenza.aws.modules.amazonS3.application.output.security;

import com.essenza.aws.modules.amazonS3.domain.model.Caller;

import java.util.Optional;

/** Puerto: identidad del llamador de la petición en curso. Vacío si la petición no trae token válido. */
@FunctionalInterface
public interface CallerContext {

    Optional<Caller> current();
}
