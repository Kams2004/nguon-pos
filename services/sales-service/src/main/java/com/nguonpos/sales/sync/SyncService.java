package com.nguonpos.sales.sync;

import com.nguonpos.sales.live.EventHub;
import io.jsonwebtoken.Claims;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

// Orchestrator only — deliberately NOT @Transactional itself, so each
// entry's own REQUIRES_NEW transaction (in SyncEntryProcessor, a separate
// bean) commits/rolls back independently. See SyncEntryProcessor's javadoc
// for why this has to be two beans, not one.
@Service
public class SyncService {

    private final SyncEntryProcessor entryProcessor;
    private final EventHub hub;

    private final com.nguonpos.sales.reset.DataReset reset;

    public SyncService(SyncEntryProcessor entryProcessor, EventHub hub, com.nguonpos.sales.reset.DataReset reset) {
        this.entryProcessor = entryProcessor;
        this.hub = hub;
        this.reset = reset;
    }

    public SaleSyncResponse syncTransactions(SaleSyncRequest request, UUID establishmentId, UUID cashierUserId, Claims claims) {
        List<SaleSyncResponse.EntryResult> results = new ArrayList<>();
        for (SaleSyncRequest.SaleEntry entry : request.entries()) {
            // Made before the data was erased (a browser that kept it): refused for good, not taken in.
            if (reset.before(entry.createdAtClient())) {
                results.add(new SaleSyncResponse.EntryResult(entry.idempotencyKey(), SaleSyncResponse.Status.REJECTED, null,
                        java.time.Instant.now(), "BEFORE_RESET"));
                continue;
            }
            results.add(entryProcessor.processSaleEntry(entry, request.terminalId(), request.gateId(), establishmentId, cashierUserId, claims));
        }
        // After every entry's own transaction has committed — admin screens
        // refetch on this, so they must never see it before the rows exist.
        long accepted = results.stream().filter(r -> r.status() == SaleSyncResponse.Status.ACCEPTED).count();
        if (accepted > 0) {
            hub.publish("SALES_CHANGED", new SyncedBatch(request.terminalId(), request.gateId(), accepted), true);
            // A new sale can settle scans that were waiting for its tickets.
            hub.publish("SCANS_CHANGED", new SyncedBatch(request.terminalId(), request.gateId(), 0), true);
        }
        return new SaleSyncResponse(results);
    }

    public ScanSyncResponse syncScans(ScanSyncRequest request, UUID establishmentId, UUID scannedByUserId, Claims claims) {
        List<ScanSyncResponse.EntryResult> results = new ArrayList<>();
        for (ScanSyncRequest.ScanEntry entry : request.entries()) {
            if (reset.before(entry.scannedAt())) {
                results.add(new ScanSyncResponse.EntryResult(entry.clientScanId(), ScanSyncResponse.SyncStatus.DUPLICATE_IGNORED, null, "BEFORE_RESET"));
                continue;
            }
            results.add(entryProcessor.processScanEntry(entry, request.terminalId(), request.gateId(), establishmentId, scannedByUserId, claims));
        }
        if (!results.isEmpty()) {
            hub.publish("SCANS_CHANGED", new SyncedBatch(request.terminalId(), request.gateId(), results.size()), true);
        }
        return new ScanSyncResponse(results);
    }

    public record SyncedBatch(UUID terminalId, UUID gateId, long count) {
    }
}
