# C&S transaction search (UAT/QA): log in to UAM, fetch every page of the search for the dates in the Examples,
# then count the records per platform type and per scheme.
#
#  * Dates, status, the fields to count by and the scheme groups are all set here – change them freely.
#  * Credentials come only from UAM_USERNAME / UAM_PASSWORD (never put them in this file).
#    Base URLs: UAM_BASE_URL (default https://ops-uam.testtoucanpay.in), CANDS_BASE_URL (default https://ops-cands.testtoucanpay.in).
#  * Read-only: only the search API is called. Customer fields are never written to the report – only counts and amounts.
#  * Scheme groups list real schemeCode values. A code returned by the API that is in no group is reported as
#    "Not grouped", so nothing is silently dropped. Codes seen in UAT on 2026-11-18: VISA, MC, UPI_NPCI, EMI,
#    NETBANKING, WALLET, NA. BNPL and RuPay did not occur that day – add their exact schemeCode values when known.

@cands @search
Feature: C&S transaction search – records per platform type and per scheme

  Background:
    Given I am logged in to UAM

  Scenario Outline: <status> transactions from <from> to <to>
    When I search C&S transactions from "<from>" to "<to>" with status "<status>"
    Then all pages are fetched and the number of records equals totalCount
    And every record is unique by "id"
    And every record has "salesDateTime" between "<from>" and "<to>"
    And every record has "txnStatus" equal to "<status>"
    And I count the records per "platformType"
    And I count the records per "schemeCode"
    And I group the records by "schemeCode":
      | group        | values     |
      | Card schemes | VISA, MC   |
      | RuPay        |            |
      | UPI          | UPI_NPCI   |
      | EMI          | EMI        |
      | BNPL         |            |
      | Wallets      | WALLET     |
      | Netbanking   | NETBANKING |
      | Not applicable (NA) | NA  |
    And I count the records per "platformType" and "schemeCode"

    Examples:
      | from       | to         | status  |
      | 2026-11-18 | 2026-11-18 | SUCCESS |
      | 2026-11-18 | 2026-11-18 | FAILED  |

  # Optional: lock in expected numbers once a day's data is agreed (example – fill with your own values).
  # Scenario: Expected platform counts for 2026-11-18
  #   When I search C&S transactions from "2026-11-18" to "2026-11-18" with status "SUCCESS"
  #   Then all pages are fetched and the number of records equals totalCount
  #   And the count per "platformType" is:
  #     | value      | count |
  #     | SMART_PAY  | 141   |
  #     | PAYU       | 35    |
