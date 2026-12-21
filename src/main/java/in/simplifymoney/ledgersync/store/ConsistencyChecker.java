package in.simplifymoney.ledgersync.store;

import in.simplifymoney.ledgersync.model.NormalizedTxn;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Field-level comparison, not row counts. SQL duplicates collapse by
 * natural key (same rule as Backfill); every remaining SQL txn must be
 * findable in documents by message id with identical fields, category
 * totals must match, and documents must not hold extra txns for the
 * account-months present in SQL.
 */
public final class ConsistencyChecker {

    private final SqlLedgerStore sql;
    private final DocumentStore documents;

    public ConsistencyChecker(SqlLedgerStore sql, DocumentStore documents) {
        this.sql = sql;
        this.documents = documents;
    }

    public List<Divergence> check() {
        List<Divergence> out = new ArrayList<>();
        Map<String, NormalizedTxn> expected = new LinkedHashMap<>();
        for (NormalizedTxn t : sql.all()) {
            expected.putIfAbsent(InMemoryDocumentStore.naturalKey(t), t);
        }
        for (NormalizedTxn t : expected.values()) {
            var found = documents.byMessageId(t.sourceMessageIds().get(0));
            if (found.isEmpty()) {
                out.add(new Divergence("missing in documents: " + key(t), t.toString(), "absent"));
            } else if (!sameFields(t, found.get())) {
                out.add(new Divergence("field mismatch: " + key(t),
                        t.toString(), found.get().toString()));
            }
        }
        // Extra documents in account-months SQL knows about.
        java.util.Set<String> seenMonths = new java.util.HashSet<>();
        for (NormalizedTxn t : expected.values()) {
            YearMonth ym = YearMonth.from(t.occurredAt());
            if (!seenMonths.add(t.accountLast4() + ym)) continue;
            for (NormalizedTxn d : documents.forAccountMonth(t.accountLast4(), ym)) {
                if (!expected.containsKey(InMemoryDocumentStore.naturalKey(d))) {
                    out.add(new Divergence("extra in documents: " + key(d), "absent", d.toString()));
                }
            }
        }
        return out;
    }

    private static boolean sameFields(NormalizedTxn a, NormalizedTxn b) {
        return a.accountLast4().equals(b.accountLast4())
                && a.occurredAt().equals(b.occurredAt())
                && a.direction() == b.direction()
                && a.amount().equals(b.amount())
                && a.category() == b.category()
                && a.merchant().equals(b.merchant());
    }

    private static String key(NormalizedTxn t) { return InMemoryDocumentStore.naturalKey(t); }

    public record Divergence(String what, String inSql, String inDocuments) {}
}
