package com.epam.reportportal.jmeter;

import org.apache.jmeter.config.Arguments;
import org.apache.jmeter.samplers.SampleResult;
import org.apache.jmeter.visualizers.backend.AbstractBackendListenerClient;
import org.apache.jmeter.visualizers.backend.BackendListenerContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

public class PerformanceErrorReporterClient extends AbstractBackendListenerClient {
    private static final Logger logger = LoggerFactory.getLogger(PerformanceErrorReporterClient.class);

    private ReportPortalService rpService;

    @Override
    public Arguments getDefaultParameters() {
        Arguments arguments = new Arguments();
        arguments.addArgument("ReportPortal_URL", "http://localhost:8080");
        arguments.addArgument("Project_Name", "default_personal");
        arguments.addArgument("API_Token", "your_api_token_here");
        arguments.addArgument("Launch_Name", "JMeter Performance Metrics");
        arguments.addArgument("Launch_Description", "Performance test execution report with SLA metrics and error details.");
        arguments.addArgument("Attach_HTML_Dashboard", "true");
        // Leave blank to disable a check. Values are global (whole launch) thresholds.
        arguments.addArgument("SLA_P95_MS", "");
        arguments.addArgument("SLA_P99_MS", "");
        arguments.addArgument("SLA_ERROR_RATE_PCT", "");
        // Sample filtering: include/exclude by label regex.
        arguments.addArgument("Sample_Include_Regex", "");
        arguments.addArgument("Sample_Exclude_Regex", "");
        return arguments;
    }

    @Override
    public void setupTest(BackendListenerContext context) throws Exception {
        logger.info("Initializing Performance Error & SLA Reporter plugin");

        String url = context.getParameter("ReportPortal_URL");
        String project = context.getParameter("Project_Name");
        String token = context.getParameter("API_Token");
        String launch = context.getParameter("Launch_Name");
        String launchDescription = context.getParameter("Launch_Description");
        boolean attachHtml = Boolean.parseBoolean(context.getParameter("Attach_HTML_Dashboard"));

        SlaConfig slaConfig = SlaConfig.fromParameters(
                context.getParameter("SLA_P95_MS"),
                context.getParameter("SLA_P99_MS"),
                context.getParameter("SLA_ERROR_RATE_PCT")
        );

        SampleFilter sampleFilter = SampleFilter.fromParameters(
                context.getParameter("Sample_Include_Regex"),
                context.getParameter("Sample_Exclude_Regex")
        );

        this.rpService = new ReportPortalService();
        this.rpService.init(url, token, project, launch, launchDescription, attachHtml, slaConfig, sampleFilter);

        super.setupTest(context);
    }

    @Override
    public void handleSampleResults(List<SampleResult> results, BackendListenerContext context) {
        for (SampleResult sr : results) {
            rpService.processSample(sr);
        }
    }

    @Override
    public void teardownTest(BackendListenerContext context) throws Exception {
        logger.info("Test finished, completing ReportPortal reporting");
        if (this.rpService != null) {
            this.rpService.shutdown();
        }
        super.teardownTest(context);
    }
}
