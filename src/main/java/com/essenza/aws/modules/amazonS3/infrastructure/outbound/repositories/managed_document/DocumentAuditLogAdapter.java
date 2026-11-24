package com.essenza.aws.modules.amazonS3.infrastructure.outbound.repositories.managed_document;

import com.essenza.aws.modules.amazonS3.application.output.repository.DocumentAuditLog;
import com.essenza.aws.modules.amazonS3.application.output.security.CallerContext;
import com.essenza.aws.modules.amazonS3.domain.model.Caller;
import com.essenza.aws.modules.amazonS3.infrastructure.outbound.persistence.mysql.amazon.managed_document.DocumentAuditEntity;
import com.essenza.aws.shared.common.audit.AuditUserResolver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Slf4j
@Repository
@RequiredArgsConstructor
public class DocumentAuditLogAdapter implements DocumentAuditLog {

    private final JpaDocumentAuditRepository audit;
    private final CallerContext callerContext;

    /** Transacción propia: la bitácora se guarda aunque la operación que la llama esté en otra. */
    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(String documentId, Integer versionNo, String action) {
        try {
            Optional<Caller> caller = callerContext.current();
            DocumentAuditEntity entry = new DocumentAuditEntity();
            entry.setDocumentPublicId(documentId);
            entry.setVersionNo(versionNo);
            entry.setAction(action);
            entry.setUserId(AuditUserResolver.currentUserId());
            entry.setSubject(caller.map(Caller::subject).map(s -> truncate(s, 150)).orElse(null));
            entry.setApplication(caller.flatMap(c -> c.claim("application")).map(s -> truncate(s, 150)).orElse(null));
            audit.save(entry);
        } catch (RuntimeException e) {
            // La bitácora no debe tumbar la operación del usuario; queda en el log para revisión.
            log.error("No se pudo registrar auditoría {} del documento {}: {}", action, documentId, e.getMessage());
        }
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
