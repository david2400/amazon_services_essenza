package com.essenza.aws.modules.amazonS3.application.output.events;

import com.essenza.aws.modules.amazonS3.domain.model.DocumentEvent;

/**
 * Puerto: entrega un evento al bus (implementación: SNS). Lanza excepción si no se pudo entregar,
 * para que el outbox lo reintente. {@code eventId} es único por evento: los consumidores lo usan para
 * descartar duplicados (la entrega es "al menos una vez").
 */
@FunctionalInterface
public interface DocumentEventPublisher {

    void publish(String eventId, DocumentEvent event);
}
