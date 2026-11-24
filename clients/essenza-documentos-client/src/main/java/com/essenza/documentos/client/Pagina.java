package com.essenza.documentos.client;

import java.util.List;

/** Una página de resultados (la numeración empieza en 0). */
public record Pagina<T>(List<T> contenido, int numero, int tamano, long totalElementos, int totalPaginas) {

    public boolean hayMas() {
        return numero + 1 < totalPaginas;
    }
}
