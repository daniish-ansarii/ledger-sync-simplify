package in.simplifymoney.ledgersync.store;

import in.simplifymoney.ledgersync.model.NormalizedTxn;
import java.util.HashSet;
import java.util.Set;

/**
 * SQL -> document store. Idempotent and resumable: natural-key upserts,
 * duplicate SQL rows (no uniqueness guarantee; see V2 seed, incl. the
 * incident row) collapse to one document. Safe to re-run after a
 * partial failure: already-written txns upsert to the same document.
 */
public final class Backfill {

    private final SqlLedgerStore source;
    private final DocumentStore target;

    public Backfill(SqlLedgerStore source, DocumentStore target) {
        this.source = source;
        this.target = target;
    }

    public Result run() {
        long read = 0, written = 0, skipped = 0;
        Set<String> seen = new HashSet<>();
        for (NormalizedTxn t : source.all()) {
            read++;
            if (!seen.add(InMemoryDocumentStore.naturalKey(t))) { skipped++; continue; }
            target.save(t);
            written++;
        }
        return new Result(read, written, skipped);
    }

    public record Result(long read, long written, long skipped) {}
}
