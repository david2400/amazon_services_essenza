package com.essenza.documentos.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;

/** URL temporal firmada para descargar una versión. No la guarde: pida otra cuando la necesite. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record UrlDescarga(String url, String fileName, Integer versionNo, Instant expiresAt) {
}
