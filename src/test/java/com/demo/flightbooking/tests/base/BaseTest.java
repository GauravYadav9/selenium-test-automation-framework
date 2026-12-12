package com.demo.flightbooking.tests.base;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.ThreadContext;
import org.testng.ITestResult;
import org.testng.annotations.*;

import com.aventstack.extentreports.ExtentReports;
import com.aventstack.extentreports.ExtentTest;
import com.aventstack.extentreports.reporter.ExtentSparkReporter;
import com.demo.flightbooking.utils.ConfigReader;
import com.demo.flightbooking.utils.DriverManager;
import com.demo.flightbooking.utils.ExtentManager;

/**
 * The base class for all test classes in the framework.
 * It handles the setup and teardown of essential components like WebDriver,
 * ExtentReports, and logging, ensuring a consistent test execution lifecycle.
 *
 * BaseTest is strictly a lifecycle manager — it does NOT dictate configuration.
 * Browser resolution is delegated entirely to ConfigReader via DriverManager.
 * BaseTest only reads the resolved browser name for MDC context and report
 * labeling.
 */
public class BaseTest {

    protected static final Logger logger = LogManager.getLogger(BaseTest.class);

    // One report instance per browser JVM. ExtentReports is thread-safe; each
    // test thread keeps its own ExtentTest in ExtentManager.
    private static volatile ExtentReports extentReports;

    // Shared list of failure summaries (thread-safe)
    protected static final List<String> failureSummaries = Collections.synchronizedList(new ArrayList<>());

    /**
     * Suite start: ensures logs/ exists, deletes the previous run's failure
     * summary, clears the shared failure list, and creates the single Extent
     * report document for this browser JVM.
     */
    @BeforeSuite(alwaysRun = true)
    public void setUpSuite() {
        Logger suiteLogger = LogManager.getLogger(this.getClass());

        File logsDir = new File("logs");
        if (!logsDir.exists() && !logsDir.mkdirs()) {
            suiteLogger.warn("Failed to create logs directory: {}", logsDir.getAbsolutePath());
        }
        suiteLogger.info("Logs directory ensured.");
        String suiteName = System.getProperty("test.suite", "default");
        File oldSummary = new File("reports/" + suiteName + "-failure-summary.txt");
        if (oldSummary.exists() && !oldSummary.delete()) {
            suiteLogger.warn("Failed to delete old failure summary: {}", oldSummary.getAbsolutePath());
        }

        // Clear failures left over from a previous suite in the same JVM so this
        // run's summary starts clean.
        failureSummaries.clear();

        // ExtentReports is thread-safe in ExtentReports 5. One document per
        // browser JVM lets all class and method threads add nodes without
        // replacing each other's report file.
        String browser = ConfigReader.getProperty("browser", "chrome").toUpperCase();
        String reportDir = System.getProperty("report.dir", browser.toLowerCase());
        String reportPath = "reports/" + reportDir + "/";
        File reportFolder = new File(reportPath);
        if (!reportFolder.exists() && !reportFolder.mkdirs()) {
            suiteLogger.warn("Failed to create report directory: {}", reportFolder.getAbsolutePath());
        }

        // File name like regression-chrome-report.html
        String reportFileName = suiteName + "-" + reportDir + "-report.html";

        // Create and configure ExtentSparkReporter
        ExtentSparkReporter sparkReporter = new ExtentSparkReporter(reportPath + reportFileName);
        sparkReporter.config().setOfflineMode(true);
        sparkReporter.config()
                .setDocumentTitle("Test Report: " + suiteName.toUpperCase() + " - " + reportDir.toUpperCase());

        // Create the one ExtentReports document and attach the reporter
        ExtentReports reports = new ExtentReports();
        reports.attachReporter(sparkReporter);
        reports.setSystemInfo("Tester", ConfigReader.getProperty("tester.name"));
        reports.setSystemInfo("OS", System.getProperty("os.name"));
        reports.setSystemInfo("Java Version", System.getProperty("java.version"));
        extentReports = reports;

        suiteLogger.info("Report will be generated at: {}{}", reportPath, reportFileName);
    }

    /**
     * This method runs before each test method.
     * It initializes the WebDriver instance for the current thread and creates a
     * new test entry in the ExtentReport.
     *
     * @param method The test method that is about to be run.
     */
    @BeforeMethod(alwaysRun = true)
    public void setUp(Method method) {
        // Resolve suite name — CI sets -Dtest.suite, local runs fall back to class name
        String mdcSuite = System.getProperty("test.suite");
        if (mdcSuite == null || mdcSuite.isBlank()) {
            mdcSuite = method.getDeclaringClass().getSimpleName();
        }

        // Read browser from ConfigReader for MDC context and report labeling only
        String browser = ConfigReader.getProperty("browser", "chrome").toUpperCase();

        // Set thread name for log4j %X{thread} pickup
        String customThreadName = "TestNG-test-" + mdcSuite.toLowerCase() + "-" + browser.toLowerCase() + "-"
                + Thread.currentThread().threadId();
        Thread.currentThread().setName(customThreadName);

        // Set MDC context for THIS thread
        ThreadContext.put("suite", mdcSuite.toUpperCase());
        ThreadContext.put("browser", browser);
        ThreadContext.put("testname", method.getName());

        Logger methodLogger = LogManager.getLogger(this.getClass());
        methodLogger.info("Browser set to: {} for test: {}", browser, method.getName());

        if (extentReports == null) {
            throw new IllegalStateException("ExtentReports was not initialized for this suite.");
        }

        // Create a test entry in the shared report with browser label
        ExtentTest test = extentReports.createTest(method.getName() + " - " + browser);
        ExtentManager.setTest(test);
        methodLogger.info("ExtentTest created for test: {} on {}", method.getName(), browser);
    }

    @AfterMethod(alwaysRun = true)
    public void tearDown(ITestResult result) {
        // Use logger after MDC is still set (cleared at the end)
        Logger methodLogger = LogManager.getLogger(this.getClass());

        // Report logging is handled by TestListener.
        // BaseTest is responsible for cleanup and CI failure summaries.

        // Add failure to summary for Jenkins email/dashboard (TestListener handles
        // ExtentReports)
        if (result.getStatus() == ITestResult.FAILURE) {
            Throwable failure = result.getThrowable();
            String rawMessage = (failure != null) ? failure.getMessage() : null;
            String firstLine = (rawMessage != null) ? rawMessage.split("\n")[0] : "no message";
            failureSummaries.add(result.getMethod().getMethodName() + " FAILED: " + firstLine);

            methodLogger.error("Test failed: {}", result.getMethod().getMethodName());
        }

        DriverManager.quitDriver();
        methodLogger.info("WebDriver quit after test: {}", result.getMethod().getMethodName());
        ExtentManager.unload();

        ThreadContext.clearAll();
    }

    /**
     * Runs once per test class. Writes the failure summary. The shared report
     * is flushed once at suite end.
     */
    @AfterClass(alwaysRun = true)
    public void tearDownClass() {
        Logger classLogger = LogManager.getLogger(this.getClass());

        // Drain the shared failure list once for this teardown. This prevents
        // previously written entries from being appended again in serial execution.
        // Note: the list is shared across classes, so this does not provide per-class
        // ownership when TestNG runs classes in parallel.
        List<String> classFailures;
        synchronized (failureSummaries) {
            classFailures = new ArrayList<>(failureSummaries);
            failureSummaries.clear();
        }

        // Write failure summary for reporting/CI visibility
        String suiteName = System.getProperty("test.suite", "default");
        String mergedSummaryFile = "reports/" + suiteName + "-failure-summary.txt";

        if (!classFailures.isEmpty()) {
            try {
                File file = new File(mergedSummaryFile);
                boolean created = file.getParentFile().mkdirs();
                if (created) {
                    classLogger.info("Reports directory created.");
                }
                try (PrintWriter out = new PrintWriter(new FileWriter(file, true))) { // append across drains
                    classFailures.forEach(out::println);
                    classLogger.info("Failure summary appended to merged file: {}", mergedSummaryFile);
                }
            } catch (IOException e) {
                // The snapshot has already been removed from the shared list; a write
                // failure here can lose these summary entries. See documented limitation.
                classLogger.error("Failed to write to merged failure summary", e);
            }
        }
    }

    /**
     * Suite end: flushes the shared report after every class has written its
     * failure summary.
     */
    @AfterSuite(alwaysRun = true)
    public void tearDownSuite() {
        Logger suiteLogger = LogManager.getLogger(BaseTest.class);
        if (extentReports != null) {
            extentReports.flush();
            suiteLogger.info("ExtentReports flushed to disk.");
        }
    }
}
