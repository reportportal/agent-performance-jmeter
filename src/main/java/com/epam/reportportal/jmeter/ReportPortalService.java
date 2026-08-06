package com.epam.reportportal.jmeter;

import com.epam.reportportal.listeners.ListenerParameters;
import com.epam.reportportal.service.Launch;
import com.epam.reportportal.service.PathParamInterceptor;
import com.epam.reportportal.service.ReportPortal;
import com.epam.ta.reportportal.ws.model.FinishExecutionRQ;
import com.epam.ta.reportportal.ws.model.FinishTestItemRQ;
import com.epam.ta.reportportal.ws.model.StartTestItemRQ;
import com.epam.ta.reportportal.ws.model.attribute.ItemAttributeResource;
import com.epam.ta.reportportal.ws.model.launch.LaunchResource;
import com.epam.ta.reportportal.ws.model.launch.StartLaunchRQ;
import com.epam.ta.reportportal.ws.model.launch.UpdateLaunchRQ;
import com.epam.ta.reportportal.ws.model.log.SaveLogRQ;
import io.reactivex.Maybe;
import okhttp3.CookieJar;
import okhttp3.OkHttpClient;
import org.apache.commons.io.FileUtils;
import org.apache.jmeter.assertions.AssertionResult;
import org.apache.jmeter.report.dashboard.ReportGenerator;
import org.apache.jmeter.samplers.SampleResult;
import org.apache.jmeter.util.JMeterUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import retrofit2.HttpException;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Calendar;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class ReportPortalService {
    private static final Logger logger = LoggerFactory.getLogger(ReportPortalService.class);
    private static final int MAX_FAILED_SAMPLES_PER_REQUEST = 20;

    private ReportPortal rp;
    private Launch launch;
    private Maybe<String> summaryItemUuid;

    private final PerformanceStatsCollector statsCollector = new PerformanceStatsCollector();
    private final Map<String, Maybe<String>> scenarioSuites = new ConcurrentHashMap<>();
    private final Map<String, Maybe<String>> requestSuites = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> scenarioRequestKeys = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> requestFailureCounts = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> reportedFailedSamples = new ConcurrentHashMap<>();
    private final Set<String> failureLimitNotices = ConcurrentHashMap.newKeySet();

    private static final String KEY_SEP = "\u0000";

    private File tempJtlFile;
    private BufferedWriter jtlWriter;
    private boolean attachHtmlDashboard = true;
    private SlaConfig slaConfig = new SlaConfig(null, null, null);
    private SampleFilter sampleFilter = SampleFilter.fromParameters("", "");
    private SlaEvaluator.Result slaResult;

    public void init(String endpoint, String apiToken, String project, String launchName,
                     String launchDescription, boolean attachHtmlDashboard, SlaConfig slaConfig,
                     SampleFilter sampleFilter) {
        logger.info("Initializing ReportPortal client");
        this.attachHtmlDashboard = attachHtmlDashboard;
        this.slaConfig = slaConfig != null ? slaConfig : new SlaConfig(null, null, null);
        this.sampleFilter = sampleFilter != null
                ? sampleFilter
                : SampleFilter.fromParameters("", "");

        ListenerParameters params = new ListenerParameters();
        params.setBaseUrl(endpoint);
        params.setApiKey(apiToken);
        params.setProjectName(project);
        params.setLaunchName(launchName);
        params.setEnable(true);

        // client-java's default CookieJar accumulates Set-Cookie values (SSO/session)
        // and eventually triggers Tomcat 400 "Request header is too large".
        // API-key auth does not need cookies.
        OkHttpClient.Builder httpClient = new OkHttpClient.Builder()
                .cookieJar(CookieJar.NO_COOKIES)
                .retryOnConnectionFailure(true)
                .addInterceptor(new PathParamInterceptor("projectName", project));

        this.rp = ReportPortal.builder()
                .withParameters(params)
                .withHttpClient(httpClient)
                .build();

        StartLaunchRQ startLaunchRQ = new StartLaunchRQ();
        startLaunchRQ.setName(launchName);
        startLaunchRQ.setStartTime(Calendar.getInstance().getTime());
        if (launchDescription != null && !launchDescription.trim().isEmpty()) {
            startLaunchRQ.setDescription(launchDescription.trim());
        }

        this.launch = rp.newLaunch(startLaunchRQ);
        this.launch.start();

        StartTestItemRQ startSummary = new StartTestItemRQ();
        startSummary.setName("Performance Summary Report");
        startSummary.setType("STEP");
        startSummary.setStartTime(Calendar.getInstance().getTime());
        this.summaryItemUuid = launch.startTestItem(startSummary);

        if (this.attachHtmlDashboard) {
            try {
                this.tempJtlFile = File.createTempFile("rp-jmeter-temp-", ".jtl");
                this.jtlWriter = new BufferedWriter(new FileWriter(tempJtlFile), 1024 * 1024);
                this.jtlWriter.write("timeStamp,elapsed,label,responseCode,responseMessage,threadName,dataType,success,failureMessage,bytes,sentBytes,grpThreads,allThreads,URL,Latency,IdleTime,Connect\n");
            } catch (IOException e) {
                logger.error("Failed to create temporary JTL file for HTML dashboard", e);
                this.attachHtmlDashboard = false;
            }
        }
    }

    public void processSample(SampleResult sr) {
        if (!sampleFilter.accept(sr)) {
            return;
        }

        statsCollector.registerSample(sr);

        if (attachHtmlDashboard && jtlWriter != null) {
            try {
                String line = String.format("%d,%d,%s,%s,%s,%s,%s,%b,%s,%d,%d,%d,%d,%s,%d,%d,%d\n",
                        sr.getTimeStamp(),
                        sr.getTime(),
                        escapeCsv(sr.getSampleLabel()),
                        sr.getResponseCode(),
                        escapeCsv(sr.getResponseMessage()),
                        escapeCsv(sr.getThreadName()),
                        sr.getDataType(),
                        sr.isSuccessful(),
                        escapeCsv(getFirstAssertionFailureMessage(sr)),
                        sr.getBytesAsLong(),
                        sr.getSentBytes(),
                        sr.getGroupThreads(),
                        sr.getAllThreads(),
                        escapeCsv(sr.getUrlAsString()),
                        sr.getLatency(),
                        sr.getIdleTime(),
                        sr.getConnectTime()
                );
                jtlWriter.write(line);
            } catch (IOException e) {
                logger.error("Failed to write sample to temporary JTL", e);
            }
        }

        reportSampleHistory(sr);
    }

    /**
     * Hierarchy:
     * 1) Scenario: {Thread Group} (SUITE)
     * 2) Request label (SUITE)
     * 3) Failed sample STEPs only (capped at {@link #MAX_FAILED_SAMPLES_PER_REQUEST})
     */
    private void reportSampleHistory(SampleResult sr) {
        String scenarioName = extractThreadGroupName(sr);
        String label = sr.getSampleLabel();
        String requestKey = requestKey(scenarioName, label);

        Maybe<String> scenarioUuid = scenarioSuites.computeIfAbsent(scenarioName, name -> {
            StartTestItemRQ startScenario = new StartTestItemRQ();
            startScenario.setName("Scenario: " + name);
            startScenario.setType("SUITE");
            startScenario.setStartTime(Calendar.getInstance().getTime());
            return launch.startTestItem(startScenario);
        });

        Maybe<String> requestUuid = requestSuites.computeIfAbsent(requestKey, key -> {
            scenarioRequestKeys
                    .computeIfAbsent(scenarioName, ignored -> ConcurrentHashMap.newKeySet())
                    .add(requestKey);

            StartTestItemRQ startRequest = new StartTestItemRQ();
            startRequest.setName(label);
            startRequest.setType("SUITE");
            startRequest.setStartTime(Calendar.getInstance().getTime());
            return launch.startTestItem(scenarioUuid, startRequest);
        });

        if (sr.isSuccessful()) {
            return;
        }

        requestFailureCounts
                .computeIfAbsent(requestKey, ignored -> new AtomicInteger(0))
                .incrementAndGet();

        int failedIndex = reportedFailedSamples
                .computeIfAbsent(requestKey, ignored -> new AtomicInteger(0))
                .incrementAndGet();
        if (failedIndex > MAX_FAILED_SAMPLES_PER_REQUEST) {
            if (failureLimitNotices.add(requestKey)) {
                ReportPortal.emitLog(requestUuid, resolvedUuid -> {
                    SaveLogRQ rq = new SaveLogRQ();
                    rq.setItemUuid(resolvedUuid);
                    rq.setLevel("WARN");
                    rq.setMessage(String.format(
                            "Failed request history capped at %d samples for '%s' in scenario '%s'. "
                                    + "Further failures are counted in metrics only.",
                            MAX_FAILED_SAMPLES_PER_REQUEST,
                            label,
                            scenarioName
                    ));
                    rq.setLogTime(Calendar.getInstance().getTime());
                    return rq;
                });
            }
            return;
        }

        StartTestItemRQ startStep = new StartTestItemRQ();
        startStep.setName(buildSampleStepName(sr));
        startStep.setType("STEP");
        startStep.setStartTime(new java.util.Date(sr.getTimeStamp()));
        Maybe<String> stepUuid = launch.startTestItem(requestUuid, startStep);

        String errorMsg = String.format(
                "REQUEST FAILURE DETAIL:\n\n" +
                        "URL/Sampler: %s\n" +
                        "Thread: %s\n" +
                        "Elapsed: %d ms\n" +
                        "Response Code: %s\n" +
                        "Response Message: %s\n\n" +
                        "--- REQUEST BODY ---\n%s\n\n" +
                        "--- RESPONSE BODY ---\n%s",
                sr.getSampleLabel(),
                sr.getThreadName(),
                sr.getTime(),
                sr.getResponseCode(),
                sr.getResponseMessage(),
                sr.getSamplerData() != null ? sr.getSamplerData() : "No Request Data",
                sr.getResponseDataAsString() != null ? truncate(sr.getResponseDataAsString(), 3000) : "No Response Data"
        );

        ReportPortal.emitLog(stepUuid, resolvedUuid -> {
            SaveLogRQ rq = new SaveLogRQ();
            rq.setItemUuid(resolvedUuid);
            rq.setLevel("ERROR");
            rq.setMessage(errorMsg);
            rq.setLogTime(new java.util.Date(sr.getTimeStamp() + sr.getTime()));
            return rq;
        });

        FinishTestItemRQ finishStep = new FinishTestItemRQ();
        finishStep.setEndTime(new java.util.Date(sr.getTimeStamp() + Math.max(sr.getTime(), 0)));
        finishStep.setStatus("FAILED");
        launch.finishTestItem(stepUuid, finishStep);
    }

    /**
     * JMeter sets thread names as "{ThreadGroupName}-{threadNumber}".
     */
    private String extractThreadGroupName(SampleResult sr) {
        String threadName = sr.getThreadName();
        if (threadName == null || threadName.isEmpty()) {
            return "Unknown";
        }
        int lastDash = threadName.lastIndexOf('-');
        if (lastDash > 0) {
            String suffix = threadName.substring(lastDash + 1);
            if (suffix.matches("\\d+")) {
                return threadName.substring(0, lastDash);
            }
        }
        return threadName;
    }

    private String requestKey(String scenarioName, String label) {
        return scenarioName + KEY_SEP + label;
    }

    private String buildSampleStepName(SampleResult sr) {
        return String.format("%s | %s | %d ms",
                sr.getThreadName() != null ? sr.getThreadName() : "thread",
                sr.getResponseCode() != null ? sr.getResponseCode() : "-",
                sr.getTime());
    }

    public void shutdown() {
        if (launch != null) {
            logger.info("Generating aggregated performance report");

            if (jtlWriter != null) {
                try {
                    jtlWriter.flush();
                    jtlWriter.close();
                } catch (IOException e) {
                    logger.error("Failed to close JTL writer", e);
                }
            }

            PerformanceStatsCollector.SamplerStats globalStats = statsCollector.getGlobalStats();
            this.slaResult = SlaEvaluator.evaluate(slaConfig, globalStats);

            emitAggregatedReportLogs(globalStats, slaResult);

            if (attachHtmlDashboard && tempJtlFile != null && tempJtlFile.exists()) {
                generateAndAttachDashboard();
            }

            boolean hasErrors = globalStats.getFailed() > 0;
            boolean slaFailed = slaConfig.hasAnyThreshold() && !slaResult.isPassed();

            FinishTestItemRQ finishSummary = new FinishTestItemRQ();
            finishSummary.setEndTime(Calendar.getInstance().getTime());
            finishSummary.setStatus(hasErrors || slaFailed ? "FAILED" : "PASSED");
            launch.finishTestItem(summaryItemUuid, finishSummary);

            // Finish 2nd-level request suites first, then 1st-level scenarios.
            for (Map.Entry<String, Maybe<String>> entry : requestSuites.entrySet()) {
                boolean requestFailed = requestFailureCounts
                        .getOrDefault(entry.getKey(), new AtomicInteger(0))
                        .get() > 0;

                FinishTestItemRQ finishRequest = new FinishTestItemRQ();
                finishRequest.setEndTime(Calendar.getInstance().getTime());
                finishRequest.setStatus(requestFailed ? "FAILED" : "PASSED");
                launch.finishTestItem(entry.getValue(), finishRequest);
            }

            for (Map.Entry<String, Maybe<String>> entry : scenarioSuites.entrySet()) {
                String scenarioName = entry.getKey();
                boolean scenarioFailed = scenarioRequestKeys
                        .getOrDefault(scenarioName, Set.of())
                        .stream()
                        .anyMatch(requestKey -> requestFailureCounts
                                .getOrDefault(requestKey, new AtomicInteger(0))
                                .get() > 0);

                FinishTestItemRQ finishScenario = new FinishTestItemRQ();
                finishScenario.setEndTime(Calendar.getInstance().getTime());
                finishScenario.setStatus(scenarioFailed ? "FAILED" : "PASSED");
                launch.finishTestItem(entry.getValue(), finishScenario);
            }

            // Finish the launch first so the queue is flushed and the launch exists on the server
            // before we update attributes.
            logger.info("Finishing ReportPortal launch");
            FinishExecutionRQ finishLaunch = new FinishExecutionRQ();
            finishLaunch.setEndTime(Calendar.getInstance().getTime());
            if (slaFailed) {
                finishLaunch.setStatus("FAILED");
            }
            launch.finish(finishLaunch);
            logger.info("ReportPortal launch finished");

            updateLaunchAttributes(globalStats, slaResult);
            cleanTempFiles();
        }
    }

    private void updateLaunchAttributes(PerformanceStatsCollector.SamplerStats globalStats,
                                        SlaEvaluator.Result slaResult) {
        try {
            if (globalStats.getTotal() <= 0) {
                return;
            }

            logger.info("Updating launch attributes with performance metrics and SLA results");
            String launchUuid = launch.start().blockingGet();
            logger.info("Launch UUID: {}", launchUuid);

            // updateLaunch requires the numeric database ID, not the UUID
            LaunchResource serverLaunch = launch.getClient()
                    .getLaunchByUuid(launchUuid)
                    .blockingGet();

            if (serverLaunch == null) {
                logger.error("Failed to retrieve launch from server; attributes update skipped");
                return;
            }

            Long dbLaunchId = serverLaunch.getLaunchId();
            logger.info("Resolved launch database ID: {}", dbLaunchId);

            UpdateLaunchRQ updateRq = new UpdateLaunchRQ();
            Set<ItemAttributeResource> attributes = new HashSet<>();

            attributes.add(createAttribute("error_rate", String.format("%.2f%%", globalStats.getErrorRate())));
            attributes.add(createAttribute("p95", String.format("%d_ms", globalStats.getPercentile(95.0))));
            attributes.add(createAttribute("p99", String.format("%d_ms", globalStats.getPercentile(99.0))));
            attributes.add(createAttribute("total_requests", String.valueOf(globalStats.getTotal())));

            if (slaConfig.hasAnyThreshold()) {
                attributes.add(createAttribute("sla_overall", slaResult.isPassed() ? "PASS" : "FAIL"));
                for (SlaEvaluator.Check check : slaResult.getChecks()) {
                    attributes.add(createAttribute("sla_" + check.getMetric(), check.getStatus().name()));
                }
                if (slaConfig.getP95Ms() != null) {
                    attributes.add(createAttribute("sla_p95_target", slaConfig.getP95Ms() + "_ms"));
                }
                if (slaConfig.getP99Ms() != null) {
                    attributes.add(createAttribute("sla_p99_target", slaConfig.getP99Ms() + "_ms"));
                }
                if (slaConfig.getErrorRatePct() != null) {
                    attributes.add(createAttribute("sla_error_rate_target",
                            String.format("%.2f%%", slaConfig.getErrorRatePct())));
                }
            }

            updateRq.setAttributes(attributes);
            launch.getClient().updateLaunch(String.valueOf(dbLaunchId), updateRq).blockingGet();
            logger.info("Updated launch attributes with performance metrics and SLA results");
        } catch (HttpException e) {
            try {
                String errorBody = e.response().errorBody() != null ? e.response().errorBody().string() : "Empty response body";
                logger.error("ReportPortal updateLaunch rejected request. HTTP status: {}, details: {}", e.code(), errorBody);
            } catch (Exception ioException) {
                logger.error("Failed to read HTTP error response body", ioException);
            }
        } catch (Exception e) {
            logger.error("Unexpected error during launch attributes update", e);
        }
    }

    private void generateAndAttachDashboard() {
        File tempReportDir = new File(System.getProperty("java.io.tmpdir"), "jmeter-rp-html-report-" + System.currentTimeMillis());
        File zipFile = new File(System.getProperty("java.io.tmpdir"), "jmeter-html-report-" + UUID.randomUUID() + ".zip");

        try {
            logger.info("Generating JMeter HTML dashboard");
            JMeterUtils.setProperty("jmeter.reportgenerator.outputdir", tempReportDir.getAbsolutePath());

            ReportGenerator generator = new ReportGenerator(tempJtlFile.getAbsolutePath(), null);
            generator.generate();
            logger.info("HTML dashboard generated");

            logger.info("Archiving report to ZIP");
            zipFolder(tempReportDir.toPath(), zipFile.toPath());

            byte[] zipBytes = Files.readAllBytes(zipFile.toPath());

            logger.info("Uploading HTML dashboard ZIP to ReportPortal");
            ReportPortal.emitLog(summaryItemUuid, resolvedUuid -> {
                SaveLogRQ rq = new SaveLogRQ();
                rq.setItemUuid(resolvedUuid);
                rq.setLevel("INFO");
                rq.setMessage("Attached full interactive JMeter HTML Dashboard. Download the ZIP file, extract it, and open 'index.html' in your browser.");
                rq.setLogTime(Calendar.getInstance().getTime());

                SaveLogRQ.File file = new SaveLogRQ.File();
                file.setContent(zipBytes);
                file.setContentType("application/zip");
                file.setName("jmeter-html-report.zip");
                rq.setFile(file);

                return rq;
            });
            logger.info("HTML dashboard uploaded");

        } catch (Exception e) {
            logger.error("Failed to generate or attach HTML dashboard to ReportPortal", e);
        } finally {
            try {
                if (tempReportDir.exists()) FileUtils.deleteDirectory(tempReportDir);
                if (zipFile.exists()) Files.delete(zipFile.toPath());
            } catch (IOException e) {
                logger.error("Failed to delete temporary directories", e);
            }
        }
    }

    private void zipFolder(Path sourceFolderPath, Path zipPath) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zipPath.toFile()));
             Stream<Path> paths = Files.walk(sourceFolderPath)) {
            paths.filter(path -> !Files.isDirectory(path))
                    .forEach(path -> {
                        ZipEntry zipEntry = new ZipEntry(sourceFolderPath.relativize(path).toString());
                        try {
                            zos.putNextEntry(zipEntry);
                            Files.copy(path, zos);
                            zos.closeEntry();
                        } catch (IOException e) {
                            logger.error("Failed to add file to ZIP: {}", path, e);
                        }
                    });
        }
    }

    private void emitAggregatedReportLogs(PerformanceStatsCollector.SamplerStats globalStats,
                                          SlaEvaluator.Result slaResult) {
        emitSummaryLog("INFO", "# FINAL PERFORMANCE AGGREGATED REPORT");

        // Only the SLA block may be ERROR when thresholds fail.
        boolean slaFailed = slaConfig.hasAnyThreshold() && !slaResult.isPassed();
        emitSummaryLog(slaFailed ? "ERROR" : "INFO", SlaEvaluator.toMarkdown(slaResult));

        emitSummaryLog("INFO", buildGlobalMetricsMarkdown(globalStats));
        emitSummaryLog("INFO", buildPerRequestMetricsMarkdown());
    }

    private void emitSummaryLog(String level, String message) {
        ReportPortal.emitLog(summaryItemUuid, resolvedUuid -> {
            SaveLogRQ rq = new SaveLogRQ();
            rq.setItemUuid(resolvedUuid);
            rq.setLevel(level);
            rq.setMessage(message);
            rq.setLogTime(Calendar.getInstance().getTime());
            return rq;
        });
    }

    private String buildGlobalMetricsMarkdown(PerformanceStatsCollector.SamplerStats globalStats) {
        return "## Global metrics\n\n"
                + String.format(
                "| Total | Success | Failed | Error %% | Min | Max | Avg | p90 | p95 | p99 |\n"
                        + "| :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |\n"
                        + "| %d | %d | %d | %.2f%% | %d | %d | %d | %d | %d | %d |\n",
                globalStats.getTotal(),
                globalStats.getSuccess(),
                globalStats.getFailed(),
                globalStats.getErrorRate(),
                globalStats.getMin(),
                globalStats.getMax(),
                globalStats.getAvg(),
                globalStats.getPercentile(90.0),
                globalStats.getPercentile(95.0),
                globalStats.getPercentile(99.0)
        );
    }

    private String buildPerRequestMetricsMarkdown() {
        StringBuilder sb = new StringBuilder();
        sb.append("## Per-request metrics\n\n");
        sb.append("| Request | Total | Success | Failed | Error % | Min (ms) | Max (ms) | Avg (ms) | 90% (ms) | 95% (ms) | 99% (ms) |\n");
        sb.append("| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |\n");

        for (PerformanceStatsCollector.SamplerStats stats : statsCollector.getStatsMap().values()) {
            sb.append(String.format(
                    "| **%s** | %d | %d | %d | %.2f%% | %d | %d | %d | %d | %d | %d |\n",
                    stats.name,
                    stats.getTotal(),
                    stats.getSuccess(),
                    stats.getFailed(),
                    stats.getErrorRate(),
                    stats.getMin(),
                    stats.getMax(),
                    stats.getAvg(),
                    stats.getPercentile(90.0),
                    stats.getPercentile(95.0),
                    stats.getPercentile(99.0)
            ));
        }
        return sb.toString();
    }

    private String escapeCsv(String value) {
        if (value == null) return "";
        if (value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains("\r")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }

    private String truncate(String text, int maxLength) {
        if (text == null) return "";
        return text.length() > maxLength ? text.substring(0, maxLength) + "\n... [TRUNCATED] ..." : text;
    }

    private void cleanTempFiles() {
        try {
            if (tempJtlFile != null && tempJtlFile.exists()) {
                Files.delete(tempJtlFile.toPath());
                logger.info("Temporary JTL file deleted");
            }
        } catch (IOException e) {
            logger.error("Failed to clean up temporary JTL file", e);
        }
    }

    private String getFirstAssertionFailureMessage(SampleResult sr) {
        AssertionResult[] assertionResults = sr.getAssertionResults();
        if (assertionResults != null && assertionResults.length > 0) {
            for (AssertionResult ar : assertionResults) {
                if (ar.isFailure() || ar.isError()) {
                    String msg = ar.getFailureMessage();
                    return msg != null ? msg : "Assertion Failed (No message)";
                }
            }
        }
        return "";
    }

    private ItemAttributeResource createAttribute(String key, String value) {
        ItemAttributeResource attr = new ItemAttributeResource();
        attr.setKey(key);
        attr.setValue(value);
        return attr;
    }
}
