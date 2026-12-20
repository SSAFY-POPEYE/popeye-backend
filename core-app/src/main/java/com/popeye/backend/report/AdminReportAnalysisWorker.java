package com.popeye.backend.report;

import java.io.IOException;

import com.popeye.web.ApiRoutingConfiguration;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tools.jackson.core.JacksonException;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "popeye.report.prometheus-url")
class AdminReportAnalysisWorker implements WebMvcConfigurer {
    private static final Logger log = LoggerFactory.getLogger(AdminReportAnalysisWorker.class);

    private final AdminReportStore reports;
    private final AdminReportAnalysis ai;

    AdminReportAnalysisWorker(AdminReportStore reports, AdminReportAnalysis ai) {
        this.reports = reports;
        this.ai = ai;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler,
                    Exception failure) {
                // The stored fallback time also releases reports if the process stops before completing the response.
                if (request.getAttribute(AdminReportCreateController.CREATED_REPORT_ID) instanceof Long reportId) {
                    reports.markAnalysisReady(reportId);
                }
            }
        }).addPathPatterns(ApiRoutingConfiguration.API_PREFIX + "/admin/reports");
    }

    @Bean
    static ThreadPoolTaskScheduler adminReportScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("admin-report-");
        return scheduler;
    }

    @Scheduled(fixedDelayString = "${popeye.report.analysis-poll-ms}", scheduler = "adminReportScheduler")
    void processReport() {
        int expired = reports.failInterruptedAnalyses();
        if (expired > 0) log.warn("Marked {} interrupted administrator report analyses as failed", expired);
        reports.nextAnalysis().ifPresent(this::analyze);
    }

    @Scheduled(fixedDelay = 3600000, initialDelay = 3600000, scheduler = "adminReportScheduler")
    void purgeExpiredIdempotencyKeys() {
        reports.purgeExpiredRequests();
    }

    private void analyze(AdminReportStore.AnalysisJob job) {
        AdminReportAnalysis.Analysis result;
        try {
            result = ai.analyze(job);
        } catch (IOException | JacksonException | IllegalArgumentException exception) {
            log.warn("Administrator report {} analysis failed ({})", job.id(), exception.getClass().getSimpleName());
            reports.finishAnalysis(job, null, 0);
            return;
        }
        reports.finishAnalysis(job, result.json(), result.mismatchCount());
    }
}
