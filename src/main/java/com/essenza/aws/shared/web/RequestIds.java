package com.essenza.aws.shared.web;

import org.slf4j.MDC;

import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Identificador de correlación de una petición o tarea ({@code X-Request-Id}). Vive en el MDC de SLF4J
 * con la clave {@value #MDC_KEY}: aparece en cada línea de log y viaja en los eventos SNS.
 */
public final class RequestIds {

    public static final String HEADER = "X-Request-Id";
    public static final String MDC_KEY = "requestId";

    /** Lo que se acepta de un cliente: corto y sin caracteres que ensucien logs o cabeceras. */
    private static final Pattern VALID = Pattern.compile("^[A-Za-z0-9._:-]{8,64}$");

    private RequestIds() {
    }

    public static Optional<String> current() {
        return Optional.ofNullable(MDC.get(MDC_KEY));
    }

    /** El id del cliente si es válido; si no, uno nuevo. */
    public static String sanitizeOrGenerate(String fromClient) {
        return fromClient != null && VALID.matcher(fromClient).matches() ? fromClient : UUID.randomUUID().toString();
    }

    /** Ejecuta una tarea programada con su propio id ({@code job-<nombre>-<8 caracteres>}). */
    public static void runAsJob(String jobName, Runnable work) {
        String previous = MDC.get(MDC_KEY);
        MDC.put(MDC_KEY, "job-" + jobName + "-" + UUID.randomUUID().toString().substring(0, 8));
        try {
            work.run();
        } finally {
            if (previous != null) {
                MDC.put(MDC_KEY, previous);
            } else {
                MDC.remove(MDC_KEY);
            }
        }
    }

}
