# JMeter ReportPortal Plugin

JMeter Backend Listener that streams performance results, failures, SLA/Quality Gate outcomes, and an optional HTML dashboard to [ReportPortal](https://reportportal.io).

## Requirements

- Java 11+
- Apache JMeter 5.5+
- ReportPortal instance with an API token

## Install

1. Download the latest `plugin-jmeter-*.jar` from [Releases](https://github.com/reportportal/plugin-jmeter/releases).
2. Copy it into `$JMETER_HOME/lib/ext/`.
3. Restart JMeter.

## Configure

Add a **Backend Listener** to your test plan and set:

| Parameter | Description | Example |
|---|---|---|
| `classname` | Fully qualified listener class | `com.epam.reportportal.jmeter.PerformanceErrorReporterClient` |
| `ReportPortal_URL` | ReportPortal API base URL | `https://rp.example.com` |
| `Project_Name` | ReportPortal project | `superadmin_personal` |
| `API_Token` | ReportPortal API key | `xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx` |
| `Launch_Name` | Launch name in ReportPortal | `JMeter Performance Metrics` |
| `Launch_Description` | Launch description in ReportPortal | `Performance test execution report with SLA metrics and error details.` |
| `Attach_HTML_Dashboard` | Generate and attach JMeter HTML report ZIP | `true` |
| `SLA_P95_MS` | Max allowed global p95 latency (ms). Blank = disabled | `500` |
| `SLA_P99_MS` | Max allowed global p99 latency (ms). Blank = disabled | `1000` |
| `SLA_ERROR_RATE_PCT` | Max allowed global error rate (%). Blank = disabled | `1.0` |
| `Sample_Include_Regex` | Only report samples whose **label** matches this Java regex. Blank = all | "^HTTP.*" or "Login|Checkout" |
| `Sample_Exclude_Regex` | Skip samples whose label matches. Applied after include | `.*Debug.*` |

### Sample filtering

Use regex on sample **labels** to keep only the requests you care about (and to drop Transaction Controllers by name if needed), for example:

- `^API/` — labels starting with `API/`
- `Login|Search|Checkout` — selected labels
- blank include — no include filter (all labels, minus exclude)

Filtering applies to stats, SLA, request history suites, failure logging, and the HTML dashboard JTL.

Matching samples are reported as:

```
Launch
├── Performance Summary Report
├── Scenario: {Thread Group A}
│   ├── {Request label}
│   │   └── failed STEP (max 20)
│   └── {Request label}
└── Scenario: {Thread Group B}
    └── ...
```

- **1st level:** Summary Report + one `Scenario: {threadGroup}` SUITE per Thread Group
- **2nd level:** request label SUITEs under the scenario (always created for matching samples)
- **3rd level:** failed sample STEPs only (max 20 per request per scenario)
- Scenario/request status **PASSED** if no failures under them, otherwise **FAILED**
## SLA / Quality Gate

Percentiles are computed with **HdrHistogram** (fixed memory, no per-request lists in heap). Full sample history for charts stays on disk as a temporary JTL used only to build the native JMeter HTML report.

When thresholds are set, the plugin:

- Evaluates global p95 / p99 / error rate against targets
- Marks the summary item (and launch, on SLA breach) as **FAILED** if any check fails
- Writes an SLA table into the summary log
- Sets launch attributes, for example:
  - `p95=420_ms`, `sla_p95_target=500_ms`, `sla_p95=PASS`
  - `sla_overall=PASS|FAIL`

Leave an SLA parameter empty to skip that check.

## Build locally

```bash
./mvnw clean package
```

The shaded plugin JAR is written to `target/plugin-jmeter-<version>.jar`.

## What gets reported

- Aggregated per-transaction metrics (count, error rate, min/max/avg, p90/p95/p99)
- Global SLA pass/fail
- Failed sampler details (request/response bodies)
- Launch attributes for metrics and SLA outcomes
- Optional interactive JMeter HTML dashboard (ZIP attachment)

## CI

GitHub Actions builds the plugin on every pull request and non-`main` push, and publishes a GitHub Release with the JAR when a `v*` tag is pushed.
