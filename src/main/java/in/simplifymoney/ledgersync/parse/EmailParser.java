package in.simplifymoney.ledgersync.parse;

import in.simplifymoney.ledgersync.model.Direction;
import in.simplifymoney.ledgersync.model.RawMessage;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Bank transaction alert emails (HDFC + ICICI share one shape). */
public final class EmailParser implements MessageParser {

    private static final Pattern BODY = Pattern.compile(
            "account ending (?<acct>\\d{4}) has been (?<dir>credited|debited) with .*?\\n"
                    + "Merchant / Remarks: (?<merchant>.+)\\n");
    private static final Pattern DATE = Pattern.compile("Date: (.+)\\n");
    // Offset matters: one corpus email is stamped +0000 and is the same
    // instant as its SMS twin in IST; ignoring it double-counts the txn.
    private static final DateTimeFormatter FMT =
            DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss Z", Locale.ENGLISH);

    @Override public boolean supports(RawMessage m) { return "email".equals(m.channel()); }

    @Override public Optional<ParsedTxn> parse(RawMessage m) {
        Matcher b = BODY.matcher(m.body());
        Matcher d = DATE.matcher(m.body());
        if (!b.find() || !d.find()) return Optional.empty();
        BigDecimal amount = Amounts.first(m.body());
        if (amount == null) return Optional.empty();
        OffsetDateTime at;
        try {
            at = OffsetDateTime.parse(d.group(1).trim(), FMT).withOffsetSameInstant(Dates.IST);
        } catch (RuntimeException e) { return Optional.empty(); }
        Direction dir = "debited".equals(b.group("dir")) ? Direction.DEBIT : Direction.CREDIT;
        return Optional.of(new ParsedTxn(b.group("acct"), at, dir, amount,
                b.group("merchant").trim(), null, m.messageId()));
    }
}
