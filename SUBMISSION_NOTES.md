# Simplify Money take-home — submission notes (DRAFT, verify by running)

## AI disclosure (put in README, in your own words)
AI tools were used (encouraged by the assignment) for: diagnosing the
incident regex, drafting parser/ingest/report code, and reviewing totals
against fixtures/corpus-a-totals.json. I ran the pipeline myself,
verified the numbers below, and can explain every part.
Concrete AI mistake to cite (pick the real one you hit): an early
prototype treated the +0000 email timestamp as IST and double-counted
the Rs 412.67 Uber debit; caught by checking the balance chain.

## Decision log points
- Natural key account+occurredAt+direction+amount; merchant excluded
  (agreed in all duplicate groups; safer if banks reword merchant).
- Email Date header parsed WITH offset, converted to IST.
- TRANSFER = paired legs (opposite account/direction, same amount and
  merchant, <=10 min). Unpaired IMPS to another person stays SPEND.
- MICRO = UPI debit <= 100 only, per assignment.
- Reconciliation: balance-chain breaks anchored on bank-stated
  balances. One break: unexplained 7500.00 debit on 4821 between
  28-29 Jul 2026, no evidencing message. Hence ledger = 256 txns and
  4821 spend 79568.38 vs totals file 257 / 87068.38 — difference is
  exactly that missing debit. Not faked.
- Document store: natural-key _id upsert, (account, occurredAt desc)
  index for Q1, per-account totals document for Q2, multikey
  sourceMessageIds index for Q3. In-memory implementation provided;
  Mongo/Dynamo examined-vs-returned at 100k NOT yet measured — do not
  claim numbers until measured on the real engine.

## Incident note (5 lines, edit to your voice)
INC-2026-09-11: whole-rupee amounts (Rs.5) were skipped because the
amount regex required paise (.XX), so the balance was read as the txn.
Reproduced with the water-can SMS; cause in parse/Amounts.java.
44 of 522 corpus messages had a whole-rupee first amount.
Fix: decimal part optional; AmountsIncidentTest fails before, passes after.
Existing tests were green because every fixture amount had paise.

## Still yours / not done
- Task 0: app install, 3 referrals, feedback one-pager.
- Task 1: teardown with screenshots.
- Walkthrough video (max 5 min), final README in your words.
- Real Mongo/Dynamo run + examined/returned numbers, docker compose.
- Legacy V2 seed rows: migrate+ingest into SQL mixes legacy duplicates
  into report; SelfCheck (in-memory) is the clean corpus-a number.
  Decide/explain how you handle legacy rows before submitting SQL report.
