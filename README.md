# ReportPortal JMeter Plugin

[![Java](https://img.shields.io/badge/Java-11%2B-orange?logo=openjdk&logoColor=white)](https://openjdk.org/)
[![ReportPortal](https://img.shields.io/badge/ReportPortal-5.x-39c2d7)](https://reportportal.io/)
[![JMeter](https://img.shields.io/badge/JMeter-5.5-d22128?logo=apache&logoColor=white)](https://jmeter.apache.org/)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)

Official [ReportPortal](https://reportportal.io) Backend Listener for **JMeter**.
It reports aggregated latency percentiles, error rates, an SLA quality gate, and the
details of failed requests into a ReportPortal launch.

Shared client, metrics, and SLA code comes from [commons-performance-java](https://github.com/reportportal/commons-performance-java).

## Requirements

- Java 11+
- ReportPortal 5.x
- JMeter 5.5

## ReportPortal setup

The plugin needs three values: **base URL**, **project name**, and **API token**.

### Base URL

Use the root URL of your ReportPortal instance — the same host you open in the browser.

| Correct | Incorrect |
|---|---|
| `https://demo.reportportal.io` | `https://demo.reportportal.io/ui/` |
| `https://rp.example.com` | `https://rp.example.com/api/v1` |
| `https://rp.example.com` | `https://rp.example.com/ui/#default_personal` |

Rules:

- Prefer **`https://`**. Plain `http://` works but the API token is sent unencrypted; the
  plugin logs a warning.
- Do **not** append `/ui`, `/api`, `/api/v1`, or a project path. The client adds the API
  path itself.
- No trailing slash required (`https://rp.example.com` and `https://rp.example.com/` are
  both fine).

### Project name

This is the **project name** (slug), **not** the numeric database id.

1. Open ReportPortal in the browser and select the project.
2. Look at the address bar. The project name is the segment after `#`, for example:

   ```text
   https://demo.reportportal.io/ui/#my_project/dashboard
                              ^^^^^^^^^^
   ```

3. Personal projects often look like `default_personal` or `john_smith_personal`.
4. Put exactly that string into `Project_Name`.

Wrong: `12345`, `My Project` (display title with spaces), or a UUID.
Right: `my_project`, `default_personal`.

### API token

1. Sign in to ReportPortal.
2. Open your **user avatar** → **Profile** (or **User profile**).
3. Find **API keys** / **Access token** and generate or copy a token.
4. Paste it into `API_Token`.

Treat the token like a password. Do not commit it to Git; prefer environment variables
or a local config that stays out of the repository.

The token must belong to a user who can create launches in the target project
(typically PROJECT_MANAGER or MEMBER with reporting rights — exact role names depend on
your ReportPortal version).

## What ends up in ReportPortal

One launch per test run, with this hierarchy:

```
Launch  (attributes: p50_ms, p95_ms, p99_ms, throughput_rps, peak_throughput_rps, sla=PASS|FAIL + your custom attributes)
├── Performance Summary Report          STEP   -> SLA table, global metrics, throughput, per-request metrics (Markdown logs)
└── Scenario: <thread group / scenario>  SUITE
    └── <request label>                  SUITE  -> PASSED, or FAILED if it had any failure;
                                              attributes: total, failed, error_rate_pct,
                                              avg_ms, p50_ms, p95_ms, p99_ms
        └── <thread> | <code> | <ms>     STEP   -> failed samples only, with an ERROR log
```

The launch description holds the SLA table, so the quality gate is visible from the
launch list. Response times are aggregated in memory with HdrHistogram — individual
successful samples are never stored or sent.

A start event is also sent to Google Analytics (agent name, plugin version, and the
JMeter version). Set `AGENT_NO_ANALYTICS` to any value to skip it.

## JMeter plugin

Implementation class (must match exactly):

```text
com.epam.reportportal.jmeter.PerformanceReporterClient
```

![JMeter Backend Listener configured for ReportPortal](media/reportportal-performance-launches.png)

### Install

**From GitHub Release (recommended)**

1. Download `plugin-jmeter-1.1.0-shaded.jar` from
   [JMeter 1.1.0 release](https://github.com/reportportal/agent-performance-jmeter/releases/tag/jmeter-v1.1.0).
2. Copy it into `$JMETER_HOME/lib/ext/`.
3. Restart JMeter (GUI or stop/start the CLI process).

**From source**

```bash
./mvnw -pl plugin-jmeter -am package
cp plugin-jmeter/target/plugin-jmeter-*-shaded.jar "$JMETER_HOME/lib/ext/"
```

Only the **`-shaded.jar`** belongs in `lib/ext`. The thin JAR without classifier is not
self-contained.

### Add and configure the Backend Listener

1. Open your test plan in JMeter.
2. Right-click the **Test Plan** (or a Thread Group) → **Add** → **Listener** →
   **Backend Listener**.
3. In **Backend Listener implementation**, select or type:

   ```text
   com.epam.reportportal.jmeter.PerformanceReporterClient
   ```

   If the class is missing from the dropdown, the shaded JAR is not on the classpath —
   check `lib/ext` and restart JMeter.
4. Fill the parameters table (see below). At minimum set:

   | Parameter | Example |
   |---|---|
   | `ReportPortal_URL` | `https://rp.example.com` |
   | `Project_Name` | `my_project` |
   | `API_Token` | *(your token)* |
   | `Launch_Name` | `Checkout load test` |

5. Keep the Backend Listener **enabled**. Place it where it can see the samples you care
   about (usually under the Test Plan so all Thread Groups are included).
6. Run the plan from the GUI (**Start**) or non-GUI:

   ```bash
   jmeter -n -t my-plan.jmx -l results.jtl
   ```

### Parameters

| Parameter | Default | Meaning |
|---|---|---|
| `ReportPortal_URL` | `http://localhost:8080` | ReportPortal base URL — see [Base URL](#base-url) |
| `Project_Name` | `default_personal` | Project **name** (slug), not numeric id — see [Project name](#project-name) |
| `API_Token` | `your_api_token_here` | User API token — see [API token](#api-token) |
| `Launch_Name` | `JMeter Performance Metrics` | Name of the launch created in ReportPortal |
| `Attach_HTML_Dashboard` | `true` | Generate the native JMeter HTML dashboard and attach it as a ZIP |
| `SLA_P95_MS` | *(empty)* | Global p95 threshold in ms; empty disables the check |
| `SLA_P99_MS` | *(empty)* | Global p99 threshold in ms; empty disables the check |
| `SLA_ERROR_RATE_PCT` | *(empty)* | Global max error rate in percent; empty disables the check |
| `SLA_MIN_THROUGHPUT_RPS` | *(empty)* | Global minimum overall mean throughput (req/s); empty disables the check |
| `SLA_MIN_PEAK_THROUGHPUT_RPS` | *(empty)* | Global minimum peak throughput (req/s); empty disables the check |
| `Throughput_Window_Seconds` | *(empty)* | Peak throughput sliding window in seconds; empty uses 1 |
| `Sample_Include_Regex` | *(empty)* | Only report labels matching this Java regex |
| `Sample_Exclude_Regex` | *(empty)* | Drop labels matching this Java regex (applied first) |
| `Attribute_1` … `Attribute_5` | *(not listed)* | Launch attributes: `key:value`, `key=value`, or a bare tag |

`Attribute_1` … `Attribute_5` are **not** created by default. Add rows manually in the
Backend Listener parameters table when you need custom launch attributes.

Examples:

```text
Attribute_1 = env:staging
Attribute_2 = release=24.3
Attribute_3 = nightly
```

### Verify the run

After the test finishes:

1. Open ReportPortal → your project → **Launches**.
2. Find the launch named as in `Launch_Name` (status PASSED or FAILED depending on SLA /
   failures).
3. Open **Performance Summary Report** — Markdown tables with global and per-request
   metrics, throughput, plus the SLA block if thresholds were set.
4. On the launch, check attributes such as `p50_ms`, `p95_ms`, `p99_ms`, `throughput_rps`,
   `peak_throughput_rps`, and `sla` when thresholds were set.
5. Under **Scenario: …**, each request SUITE has attributes (`total`, `failed`,
   `error_rate_pct`, `avg_ms`, `p50_ms`, `p95_ms`, `p99_ms`).
6. Open a request that failed — you should see up to 20 failed sample steps with response
   details.

If nothing appears in ReportPortal, check the JMeter log (`jmeter.log`) for ReportPortal
HTTP errors: wrong URL, wrong project name, or invalid token are the usual causes.

### HTML dashboard attachment

With `Attach_HTML_Dashboard=true` the plugin writes a temporary JTL during the run,
builds the standard JMeter HTML report at teardown, and uploads
`jmeter-html-report.zip` under the summary item.

Download the ZIP from the launch log, extract it, and open `index.html` in a browser.
ReportPortal cannot render that dashboard inline. For large tests the ZIP can be heavy —
set `Attach_HTML_Dashboard` to `false` if you do not need it.

### Official vs community plugin

There is a separate community Backend Listener in the Plugins Manager under id
`jmeter.backendlistener.reportportal` (different vendor and class).

| | Official (this repo) | Community |
|---|---|---|
| Class | `com.epam.reportportal.jmeter.PerformanceReporterClient` | `io.github.prasantmohanty…ReportPortalBackendClient` |
| Vendor | ReportPortal | Prasanta Mohanty |
| Source | [agent-performance-jmeter](https://github.com/reportportal/agent-performance-jmeter) | separate GitHub project |

Use only **one** of them in a given test plan.

## Build

```bash
./mvnw clean package
```

The drop-in JAR is `target/plugin-jmeter-<version>-shaded.jar`.

## Release

- Tag `v<version>` (for example `v1.1.0`), or run the Release workflow with a version.
- The JAR is attached to the GitHub Release. This plugin is not published to Maven Central.

## License

Apache License 2.0. See [LICENSE](LICENSE).
