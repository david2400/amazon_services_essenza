package com.essenza.aws.modules.amazonS3.domain.exception;

/** La versión pedida existe pero aún no se puede descargar (p. ej. en análisis antivirus). Responde 409. */
public class DocumentNotReadyException extends RuntimeException {

    public DocumentNotReadyException(String message) {
        super(message);
    }
}
