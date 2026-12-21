package in.simplifymoney.ledgersync;

import static org.junit.jupiter.api.Assertions.assertEquals;

import in.simplifymoney.ledgersync.parse.Amounts;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** INC-2026-09-11: a whole-rupee amount was skipped and the balance was read instead. */
class AmountsIncidentTest {

    private static final String WATER_CAN =
            "Rs.5 debited from a/c **4821 on 04-07-26 at 07:19 to UPI/WATER CAN. "
                    + "Avl Bal: Rs.92,213.10. Not you? Call 18002586161";

    @Test
    void wholeRupeeAmountIsNotReplacedByTheBalance() {
        assertEquals(new BigDecimal("5.00"), Amounts.first(WATER_CAN));
        assertEquals(new BigDecimal("92213.10"), Amounts.statedBalance(WATER_CAN));
    }

    @Test
    void wholeRupeeAmountWithSeparators() {
        assertEquals(new BigDecimal("18000.00"),
                Amounts.first("credited with INR 18,000 on 01/07/2026. Avl Bal Rs.49,882.25"));
    }
}
