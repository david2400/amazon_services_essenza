package com.essenza.aws.modules.amazonS3.domain.model;

import java.time.Clock;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Locale;
import java.util.UUID;

/** Convención de claves S3 de los documentos v2: la decide el servicio, nunca el consumidor. */
public final class DocumentKeys {

    private DocumentKeys() {
    }

    /** {@code {carpeta del proyecto}/tipo-{id}|general/{aaaa}/{mm}} (UTC). */
    public static String folder(String bucketFolder, Integer documentTypeId, Clock clock) {
        ZonedDateTime now = ZonedDateTime.now(clock.withZone(ZoneOffset.UTC));
        String base = bucketFolder == null ? "" : bucketFolder.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String type = documentTypeId != null ? "tipo-" + documentTypeId : "general";
        String path = type + "/" + now.getYear() + "/" + String.format("%02d", now.getMonthValue());
        return base.isEmpty() ? path : base + "/" + path;
    }

    /** {@code {folder}/{uuid}.{ext}}: extensión solo alfanumérica (máx. 10), si no "bin". */
    public static String objectKey(String folder, String originalName) {
        String extension = "bin";
        if (originalName != null && originalName.contains(".")) {
            String candidate = originalName.substring(originalName.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
            if (candidate.matches("[a-z0-9]{1,10}")) {
                extension = candidate;
            }
        }
        String name = UUID.randomUUID() + "." + extension;
        return folder == null || folder.isBlank() ? name : folder + "/" + name;
    }

    /** Nombre original sin rutas (algunos navegadores envían C:\...\archivo.pdf), máx. 255. */
    public static String originalName(String name) {
        if (name == null || name.isBlank()) {
            return "archivo";
        }
        String clean = name.replace('\\', '/');
        clean = clean.substring(clean.lastIndexOf('/') + 1).trim();
        if (clean.length() > 255) {
            clean = clean.substring(clean.length() - 255);
        }
        return clean.isEmpty() ? "archivo" : clean;
    }
}
