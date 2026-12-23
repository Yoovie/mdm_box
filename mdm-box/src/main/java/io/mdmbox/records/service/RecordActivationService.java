package io.mdmbox.records.service;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.common.ApiException;
import io.mdmbox.integration.outbox.OutboxService;
import io.mdmbox.records.store.RecordRepository;
import io.mdmbox.records.store.RecordRepository.ActivationRow;

/**
 * Активация planned-версий при наступлении valid_from.
 * Батч до 500 версий выполняется одной транзакцией; при ошибке конкретной
 * версии весь батч откатывается, версия помечается в
 * record_version_activation_log и получает задачу стюарду, после чего батч
 * повторяется без неё.
 */
@Service
public class RecordActivationService {

    private static final Logger log = LoggerFactory.getLogger(RecordActivationService.class);
    private static final int BATCH_SIZE = 500;
    private static final int MAX_FAILED_ATTEMPTS_PER_TICK = 100;
    private static final int MAX_ERROR_LENGTH = 4000;

    private final ObjectMapper mapper;
    private final RecordRepository records;
    private final OutboxService outbox;
    private final StewardTaskService stewardTasks;
    private final TransactionTemplate transactions;

    public RecordActivationService(ObjectMapper mapper, RecordRepository records,
                                   OutboxService outbox, StewardTaskService stewardTasks,
                                   PlatformTransactionManager transactionManager) {
        this.mapper = mapper;
        this.records = records;
        this.outbox = outbox;
        this.stewardTasks = stewardTasks;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @Scheduled(fixedDelayString = "${mdm.activation.fixed-delay:1000}")
    public int activateDueVersions() {
        int failedAttempts = 0;
        while (failedAttempts < MAX_FAILED_ATTEMPTS_PER_TICK) {
            try {
                Integer activated = transactions.execute(status -> activateChunk());
                return activated == null ? 0 : activated;
            } catch (ActivationFailure failure) {
                failedAttempts++;
                if (!recordFailure(failure.version, failure.getCause())) {
                    return 0;
                }
            } catch (RuntimeException e) {
                log.error("Не удалось выполнить батч активации записей", e);
                return 0;
            }
        }
        log.warn("Активация записей: превышен лимит {} ошибок за тик; продолжение на следующем тике",
                MAX_FAILED_ATTEMPTS_PER_TICK);
        return 0;
    }

    private int activateChunk() {
        List<ActivationRow> dueVersions = records.findDueVersionsForActivation(BATCH_SIZE);
        for (ActivationRow version : dueVersions) {
            try {
                Map<String, Object> attributes = attributesOf(version);
                records.updateCurrentVersion(version.entityId(), version.recordId(), version.id());
                outbox.append("Updated", version.entityCode(), version.goldenKey(),
                        version.version(), version.entityVersion(), version.sourceSystem(),
                        version.correlationId(),
                        outbox.snapshot(version.goldenKey(), version.version(), version.entityVersion(),
                                version.recordStatus(), version.validFrom(), version.validTo(),
                                attributes));
            } catch (RuntimeException e) {
                if (isInfrastructureFailure(e)) {
                    throw e;
                }
                throw new ActivationFailure(version, e);
            }
        }
        return dueVersions.size();
    }

    private boolean isInfrastructureFailure(RuntimeException error) {
        if (error instanceof TransientDataAccessException
                || error instanceof DataAccessResourceFailureException
                || error instanceof QueryTimeoutException) {
            return true;
        }
        if (error instanceof DataAccessException dataAccess) {
            Throwable cause = dataAccess.getMostSpecificCause();
            if (cause instanceof SQLException sql && sql.getSQLState() != null
                    && sql.getSQLState().startsWith("08")) {
                return true;
            }
        }
        return false;
    }

    private boolean recordFailure(ActivationRow version, Throwable error) {
        String message = error == null ? "неизвестная ошибка" : error.getMessage();
        if (message == null || message.isBlank()) {
            message = error == null ? "неизвестная ошибка" : error.getClass().getSimpleName();
        }
        if (message.length() > MAX_ERROR_LENGTH) {
            message = message.substring(0, MAX_ERROR_LENGTH);
        }
        String errorMessage = message;
        log.warn("Не удалось активировать запись {} версии {} сущности {}: {}",
                version.goldenKey(), version.version(), version.entityCode(), errorMessage);
        try {
            transactions.executeWithoutResult(status -> {
                Long logId = records.insertActivationFailure(
                        version.entityId(), version.id(), errorMessage).orElse(null);
                if (logId == null) {
                    return;
                }
                UUID taskId = stewardTasks.createActivationFailedTask(
                        version.entityCode(), version.goldenKey(), version.version(), errorMessage);
                records.linkActivationFailureTask(logId, taskId);
            });
            return true;
        } catch (RuntimeException e) {
            log.error("Не удалось зафиксировать ошибку активации записи "
                    + version.goldenKey() + " версии " + version.version(), e);
            return false;
        }
    }

    private Map<String, Object> attributesOf(ActivationRow version) {
        try {
            return mapper.readValue(version.value(), new TypeReference<>() {});
        } catch (Exception e) {
            throw new ApiException("битый jsonb у записи " + version.goldenKey());
        }
    }

    private static final class ActivationFailure extends RuntimeException {
        private final ActivationRow version;

        private ActivationFailure(ActivationRow version, Throwable cause) {
            super(cause);
            this.version = version;
        }
    }
}
