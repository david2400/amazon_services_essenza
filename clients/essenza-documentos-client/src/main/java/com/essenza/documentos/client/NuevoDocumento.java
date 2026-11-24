package com.essenza.documentos.client;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Datos de un documento nuevo. Solo {@code bucketAwsId} es obligatorio.
 * <pre>{@code
 * NuevoDocumento.en(12L).tipo(3).negocio("SOLICITUD", "4711").metadato("origen", "portal")
 * }</pre>
 */
public final class NuevoDocumento {

    private final Long bucketAwsId;
    private Integer documentTypeId;
    private String businessEntity;
    private String businessId;
    private String fileName;
    private String contentType;
    private final Map<String, String> metadata = new LinkedHashMap<>();

    private NuevoDocumento(Long bucketAwsId) {
        if (bucketAwsId == null || bucketAwsId < 1) {
            throw new IllegalArgumentException("bucketAwsId es obligatorio");
        }
        this.bucketAwsId = bucketAwsId;
    }

    /** Documento del proyecto (bucket_aws_id) indicado. */
    public static NuevoDocumento en(long bucketAwsId) {
        return new NuevoDocumento(bucketAwsId);
    }

    public NuevoDocumento tipo(int documentTypeId) {
        this.documentTypeId = documentTypeId;
        return this;
    }

    /** Entidad y llave de negocio a la que pertenece el documento, p. ej. ("SOLICITUD", "4711"). */
    public NuevoDocumento negocio(String entidad, String id) {
        this.businessEntity = entidad;
        this.businessId = id;
        return this;
    }

    public NuevoDocumento metadato(String clave, String valor) {
        this.metadata.put(clave, valor);
        return this;
    }

    /** Nombre con el que se guarda. Por defecto, el nombre del archivo local. */
    public NuevoDocumento nombre(String fileName) {
        this.fileName = fileName;
        return this;
    }

    /** Tipo MIME declarado. Por defecto se adivina por la extensión (el servicio verifica el real). */
    public NuevoDocumento contentType(String contentType) {
        this.contentType = contentType;
        return this;
    }

    Long bucketAwsId() { return bucketAwsId; }
    Integer documentTypeId() { return documentTypeId; }
    String businessEntity() { return businessEntity; }
    String businessId() { return businessId; }
    String fileName() { return fileName; }
    String contentType() { return contentType; }
    Map<String, String> metadata() { return metadata; }
}
