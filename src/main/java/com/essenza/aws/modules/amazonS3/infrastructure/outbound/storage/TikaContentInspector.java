package com.essenza.aws.modules.amazonS3.infrastructure.outbound.storage;

import com.essenza.aws.modules.amazonS3.application.output.storage.ContentInspector;
import org.apache.tika.Tika;
import org.springframework.stereotype.Component;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;

/** Detección por magic bytes con Apache Tika (tika-core: solo detección, sin parsers). */
@Component
public class TikaContentInspector implements ContentInspector {

    private final Tika tika = new Tika();

    @Override
    public String detectMediaType(InputStream content, String fileName) throws IOException {
        // Tika necesita mark/reset; solo lee los primeros KB.
        try (InputStream in = new BufferedInputStream(content)) {
            return tika.detect(in, fileName);
        }
    }
}
