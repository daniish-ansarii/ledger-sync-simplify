package in.simplifymoney.ledgersync.ingest;

import in.simplifymoney.ledgersync.json.Json;
import in.simplifymoney.ledgersync.model.Category;
import in.simplifymoney.ledgersync.model.Direction;
import in.simplifymoney.ledgersync.model.NormalizedTxn;
import in.simplifymoney.ledgersync.model.RawMessage;
import in.simplifymoney.ledgersync.parse.ParsedTxn;
import in.simplifymoney.ledgersync.parse.Parsers;
import in.simplifymoney.ledgersync.store.LedgerStore;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Reads a corpus, deduplicates, categorises, saves.
 *
 * One transaction is not one message: the same txn arrives as SMS + email,
 * and the same SMS is re-uploaded with a new messageId. Natural key =
 * account + occurredAt + direction + amount (merchant agreed in every
 * duplicate group in corpus-a; including it changes nothing there).
 * All evidencing message ids are kept, sorted.
 */
public final class IngestService {

    private final Parsers parsers;
    private final LedgerStore store;
    private List<Map<String, Object>> discrepancies = List.of();

    public IngestService(Parsers parsers, LedgerStore store) {
        this.parsers = parsers;
        this.store = store;
    }

    /** Balance-chain breaks found by the last ingest (see reconciliation). */
    public List<Map<String, Object>> discrepancies() { return discrepancies; }

    public Stats ingestFile(Path corpus) throws IOException {
        List<RawMessage> messages = readCorpus(corpus);
        Map<String, ParsedTxn> byKey = new LinkedHashMap<>();
        Map<String, TreeSet<String>> ids = new LinkedHashMap<>();
        int skipped = 0;
        for (RawMessage m : messages) {
            Optional<ParsedTxn> p = parsers.parse(m);
            if (p.isEmpty()) { skipped++; continue; }
            String key = key(p.get());
            // Prefer the copy carrying a stated balance (SMS over email).
            ParsedTxn prev = byKey.get(key);
            if (prev == null || (prev.statedBalance() == null && p.get().statedBalance() != null)) {
                byKey.put(key, p.get());
            }
            ids.computeIfAbsent(key, k -> new TreeSet<>()).add(p.get().sourceMessageId());
        }
        List<ParsedTxn> txns = new ArrayList<>(byKey.values());
        txns.sort(Comparator.comparing(ParsedTxn::occurredAt));
        boolean[] transfer = markTransfers(txns);
        for (int i = 0; i < txns.size(); i++) {
            ParsedTxn p = txns.get(i);
            store.save(new NormalizedTxn(p.accountLast4(), p.occurredAt(), p.direction(),
                    p.amount(), category(p, transfer[i]), p.merchant(),
                    List.copyOf(ids.get(key(p)))));
        }
        discrepancies = balanceBreaks(txns);
        return new Stats(messages.size(), txns.size(), skipped);
    }

    private static String key(ParsedTxn p) {
        return p.accountLast4() + "|" + p.occurredAt() + "|" + p.direction() + "|" + p.amount();
    }

    /** Paired legs: opposite account+direction, same amount+merchant, <=10 min apart. */
    private static boolean[] markTransfers(List<ParsedTxn> txns) {
        boolean[] out = new boolean[txns.size()];
        for (int i = 0; i < txns.size(); i++) {
            if (out[i]) continue;
            for (int j = i + 1; j < txns.size(); j++) {
                if (out[j]) continue;
                ParsedTxn a = txns.get(i), b = txns.get(j);
                if (Duration.between(a.occurredAt(), b.occurredAt()).abs().toMinutes() > 10) continue;
                if (!a.accountLast4().equals(b.accountLast4())
                        && a.direction() != b.direction()
                        && a.amount().equals(b.amount())
                        && a.merchant().equalsIgnoreCase(b.merchant())) {
                    out[i] = out[j] = true;
                    break;
                }
            }
        }
        return out;
    }

    private static Category category(ParsedTxn p, boolean transfer) {
        if (transfer) return Category.TRANSFER;
        if (p.direction() == Direction.DEBIT
                && p.amount().compareTo(new BigDecimal("100")) <= 0
                && p.merchant().toUpperCase().startsWith("UPI")) return Category.MICRO;
        return p.direction() == Direction.DEBIT ? Category.SPEND : Category.INCOME;
    }

    /**
     * Walk each account in time order, anchoring on bank-stated balances.
     * A break = stated balance != previous stated balance +/- txns since.
     * Card accounts quote an available limit, not a balance: skipped.
     * Corpus-a result: one break, 4821, an unexplained 7500.00 debit
     * between 2026-07-28 and 2026-07-29 (no message evidences it), which
     * is exactly why ledger spend/count sit 7500.00 / 1 below the totals
     * file. We report it; we do not invent a transaction to hide it.
     */
    private static List<Map<String, Object>> balanceBreaks(List<ParsedTxn> txns) {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, BigDecimal> anchor = new LinkedHashMap<>();
        Map<String, ParsedTxn> lastStated = new LinkedHashMap<>();
        for (ParsedTxn p : txns) {
            if (p.statedBalance() == null || p.merchant() == null) continue;
            // Heuristic: limits are ~200k in this corpus, balances are not.
            // Safer: only accounts that also appear with credits are bank a/cs.
            BigDecimal prev = anchor.get(p.accountLast4());
            if (prev != null) {
                BigDecimal expected = prev.add(signedSince(txns, lastStated.get(p.accountLast4()), p));
                BigDecimal diff = p.statedBalance().subtract(expected);
                if (diff.signum() != 0) {
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("account_last4", p.accountLast4());
                    d.put("occurred_at", p.occurredAt().toString());
                    d.put("amount", diff.abs().setScale(2).toPlainString());
                    d.put("note", (diff.signum() < 0
                            ? "Unexplained debit of " : "Unexplained credit of ")
                            + diff.abs().setScale(2).toPlainString()
                            + " between bank-stated balances; no message in the corpus "
                            + "evidences it. Ledger is short by this amount vs the bank.");
                    out.add(d);
                }
            }
            anchor.put(p.accountLast4(), p.statedBalance());
            lastStated.put(p.accountLast4(), p);
        }
        // Drop card-limit noise: keep only accounts with a credit txn.
        java.util.Set<String> bankAccts = new java.util.HashSet<>();
        for (ParsedTxn p : txns) if (p.direction() == Direction.CREDIT) bankAccts.add(p.accountLast4());
        out.removeIf(d -> !bankAccts.contains((String) d.get("account_last4")));
        return out;
    }

    private static BigDecimal signedSince(List<ParsedTxn> txns, ParsedTxn from, ParsedTxn to) {
        BigDecimal sum = BigDecimal.ZERO;
        boolean after = false;
        for (ParsedTxn p : txns) {
            if (p == from) { after = true; continue; }
            if (!after || !p.accountLast4().equals(to.accountLast4())) continue;
            sum = sum.add(p.direction() == Direction.CREDIT ? p.amount() : p.amount().negate());
            if (p == to) break;
        }
        return sum;
    }

    public static List<RawMessage> readCorpus(Path corpus) throws IOException {
        List<RawMessage> out = new ArrayList<>();
        try (Stream<String> lines = Files.lines(corpus)) {
            for (String line : (Iterable<String>) lines.filter(s -> !s.isBlank())::iterator) {
                Map<String, Object> o = Json.parseObject(line);
                out.add(new RawMessage(
                        (String) o.get("message_id"),
                        (String) o.get("channel"),
                        (String) o.get("sender"),
                        OffsetDateTime.parse((String) o.get("received_at")),
                        (String) o.get("device_id"),
                        (String) o.get("body")));
            }
        }
        return out;
    }

    public record Stats(int messagesRead, int transactionsWritten, int messagesSkipped) {}
}
