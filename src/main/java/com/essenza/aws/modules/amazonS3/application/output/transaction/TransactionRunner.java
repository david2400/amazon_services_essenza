package com.essenza.aws.modules.amazonS3.application.output.transaction;

import java.util.function.Supplier;

/**
 * Ejecuta varias escrituras en la base como una sola unidad (todo o nada). Se usa para guardar un
 * cambio y su evento del outbox juntos: si el evento no se puede encolar, el cambio tampoco queda.
 * Nunca envuelva aquí llamadas a AWS: una transacción abierta durante una llamada de red retiene
 * conexiones y bloqueos.
 */
public interface TransactionRunner {

    <T> T inTransaction(Supplier<T> work);

    default void inTransaction(Runnable work) {
        inTransaction(() -> {
            work.run();
            return null;
        });
    }

    /** Sin transacción real: para pruebas unitarias. */
    static TransactionRunner direct() {
        return new TransactionRunner() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                return work.get();
            }
        };
    }
}
