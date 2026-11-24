package com.essenza.aws.modules.amazonS3.application.output.storage;

import java.io.IOException;
import java.io.InputStream;

/** Puerto: detecta el tipo MIME real de un archivo a partir de sus primeros bytes. */
@FunctionalInterface
public interface ContentInspector {

    /**
     * @param content  contenido del archivo (solo se leen los primeros bytes)
     * @param fileName nombre original, usado solo como pista cuando los bytes no son concluyentes
     * @return tipo MIME detectado; {@code application/octet-stream} si no se reconoce
     */
    String detectMediaType(InputStream content, String fileName) throws IOException;
}
