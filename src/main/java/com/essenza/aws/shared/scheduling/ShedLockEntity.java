package com.essenza.aws.shared.scheduling;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * Tabla de bloqueos de ShedLock ({@code shedlock}). La aplicación no la usa por JPA: existe solo para
 * que {@code ddl-auto: update} cree la tabla con el formato que espera
 * {@code JdbcTemplateLockProvider} (sin SQL manual). Una fila por tarea programada.
 */
@Entity
@Table(name = "shedlock")
@Getter
@NoArgsConstructor
public class ShedLockEntity {

    @Id
    @Column(name = "name", length = 64, nullable = false)
    private String name;

    @Column(name = "lock_until", nullable = false, columnDefinition = "TIMESTAMP(3)")
    private Instant lockUntil;

    @Column(name = "locked_at", nullable = false, columnDefinition = "TIMESTAMP(3)")
    private Instant lockedAt;

    @Column(name = "locked_by", length = 255, nullable = false)
    private String lockedBy;
}
