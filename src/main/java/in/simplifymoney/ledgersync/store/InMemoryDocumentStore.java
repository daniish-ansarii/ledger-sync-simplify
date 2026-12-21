package in.simplifymoney.ledgersync.store;

import in.simplifymoney.ledgersync.model.Category;
import in.simplifymoney.ledgersync.model.NormalizedTxn;
import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Document-store design, implemented in memory so it runs anywhere.
 * The document shape is the design; swapping the maps for MongoDB /
 * DynamoDB is mechanical:
 *
 *   txn document:  _id = natural key (account|occurredAt|direction|amount)
 *                  accountLast4, occurredAt, direction, amount, category,
 *                  merchant, sourceMessageIds[]
 *   Q1 account+month: compound index (accountLast4, occurredAt desc)
 *                     -> examined == returned
 *   Q2 category totals: one totals document per account, $inc on save
 *                     -> examined 1, returned 1 (4 categories in one doc)
 *   Q3 by message id: multikey index on sourceMessageIds
 *                     -> examined == returned (0 or 1)
 * save() is an upsert on _id, so re-saving the same txn is idempotent.
 * NOTE: examined/returned at 100k must be measured on the real engine
 * (explain / ScannedCount) before claiming numbers in the README.
 */
public final class InMemoryDocumentStore implements DocumentStore {

    private final Map<String, NormalizedTxn> byKey = new LinkedHashMap<>();
    private final Map<String, String> keyByMessageId = new LinkedHashMap<>();
    private final Map<String, Map<Category, BigDecimal>> totals = new LinkedHashMap<>();

    public static String naturalKey(NormalizedTxn t) {
        return t.accountLast4() + "|" + t.occurredAt() + "|" + t.direction() + "|" + t.amount();
    }

    @Override public synchronized void save(NormalizedTxn txn) {
        String key = naturalKey(txn);
        NormalizedTxn prev = byKey.put(key, txn);
        if (prev != null) { // upsert: undo old totals, merge message ids
            addTotals(prev, prev.amount().negate());
            java.util.TreeSet<String> ids = new java.util.TreeSet<>(prev.sourceMessageIds());
            ids.addAll(txn.sourceMessageIds());
            txn = new NormalizedTxn(txn.accountLast4(), txn.occurredAt(), txn.direction(),
                    txn.amount(), txn.category(), txn.merchant(), List.copyOf(ids));
            byKey.put(key, txn);
        }
        addTotals(txn, txn.amount());
        for (String id : txn.sourceMessageIds()) keyByMessageId.put(id, key);
    }

    private void addTotals(NormalizedTxn t, BigDecimal delta) {
        totals.computeIfAbsent(t.accountLast4(), k -> new LinkedHashMap<>())
                .merge(t.category(), delta, BigDecimal::add);
    }

    @Override public List<NormalizedTxn> forAccountMonth(String accountLast4, YearMonth month) {
        List<NormalizedTxn> out = new ArrayList<>();
        for (NormalizedTxn t : byKey.values()) {
            if (t.accountLast4().equals(accountLast4)
                    && YearMonth.from(t.occurredAt()).equals(month)) out.add(t);
        }
        out.sort(Comparator.comparing(NormalizedTxn::occurredAt).reversed());
        return out;
    }

    @Override public Map<Category, BigDecimal> categoryTotals(String accountLast4) {
        Map<Category, BigDecimal> out = new LinkedHashMap<>();
        for (Category c : Category.values()) {
            out.put(c, totals.getOrDefault(accountLast4, Map.of())
                    .getOrDefault(c, BigDecimal.ZERO.setScale(2)));
        }
        return out;
    }

    @Override public Optional<NormalizedTxn> byMessageId(String messageId) {
        String key = keyByMessageId.get(messageId);
        return key == null ? Optional.empty() : Optional.ofNullable(byKey.get(key));
    }

    public long count() { return byKey.size(); }
}
