package io.mdmbox.records.service;

import java.util.List;
import java.util.Map;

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

@Service
public class RecordActivationService {

    private static final int BATCH_SIZE = 500;

    private final ObjectMapper mapper;
    private final RecordRepository records;
    private final OutboxService outbox;
    private final TransactionTemplate transactions;

    public RecordActivationService(ObjectMapper mapper, RecordRepository records,
                                   OutboxService outbox, PlatformTransactionManager transactionManager) {
        this.mapper = mapper;
        this.records = records;
        this.outbox = outbox;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @Scheduled(fixedDelayString = "${mdm.activation.fixed-delay:1000}")
    public int activateDueVersions() {
        return transactions.execute(status -> activateChunk());
    }

    private int activateChunk() {
        List<ActivationRow> dueVersions = records.findDueVersionsForActivation(BATCH_SIZE);
        for (ActivationRow version : dueVersions) {
            records.updateCurrentVersion(version.entityId(), version.recordId(), version.id());
            outbox.append("Updated", version.entityCode(), version.goldenKey(),
                    version.version(), version.entityVersion(), version.sourceSystem(),
                    version.correlationId(),
                    outbox.snapshot(version.goldenKey(), version.version(), version.entityVersion(),
                            version.recordStatus(), version.validFrom(), version.validTo(),
                            attributesOf(version)));
        }
        return dueVersions.size();
    }

    private Map<String, Object> attributesOf(ActivationRow version) {
        try {
            return mapper.readValue(version.value(), new TypeReference<>() {});
        } catch (Exception e) {
            throw new ApiException("битый jsonb у записи " + version.goldenKey());
        }
    }
}
