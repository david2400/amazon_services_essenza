package com.essenza.documentos.client;

/**
 * Error de la API de documentos. {@link #status()} es el código HTTP (0 si no hubo respuesta):
 * 400 datos inválidos, 401/403 token, 404 no existe o no es de su aplicativo, 409 aún no listo
 * (antivirus) o conflicto, 502 falla de AWS.
 */
public class DocumentosException extends RuntimeException {

    private final int status;
    private final String responseBody;

    public DocumentosException(int status, String message, String responseBody) {
        super(message);
        this.status = status;
        this.responseBody = responseBody;
    }

    public DocumentosException(String message, Throwable cause) {
        super(message, cause);
        this.status = 0;
        this.responseBody = null;
    }

    public int status() {
        return status;
    }

    public String responseBody() {
        return responseBody;
    }

    public boolean isNotFound() {
        return status == 404;
    }

    public boolean isNotReady() {
        return status == 409;
    }
}
