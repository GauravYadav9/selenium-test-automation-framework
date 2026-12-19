package com.demo.flightbooking.tests.base;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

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

    // Failure summaries keyed by the owning test class. Parallel classes drain
    // only their own entries, and anything unclaimed is reported at suite end
    // instead of being silently dropped.
    private static final Map<Class<?>, List<String>> failureSummariesByClass = new ConcurrentHashMap<>();
    private static final Object summaryWriteLock = new Object();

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
        File oldSummary = new File(failureSummaryFileName(suiteName));
        if (oldSummary.exists() && !oldSummary.delete()) {
            suiteLogger.warn("Failed to delete old failure summary: {}", oldSummary.getAbsolutePath());
        }

        // Clear failures left over from a previous suite in the same JVM so this
        // run's summary starts clean.
        failureSummariesByClass.clear();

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
     * Creates an Extent test entry and initializes the logging context.
     * DriverManager creates the WebDriver on the first getDriver() call.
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

        // Set a descriptive thread name for Log4j's %t pattern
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
        // quitDriver() removes the browser MDC key before the WebDriver quit log.
        Logger methodLogger = LogManager.getLogger(this.getClass());

        // Report logging is handled by TestListener.
        // BaseTest is responsible for cleanup and CI failure summaries.

        // Add failure to summary for Jenkins email/dashboard (TestListener handles
        // ExtentReports)
        if (result.getStatus() == ITestResult.FAILURE) {
            Throwable failure = result.getThrowable();
            String rawMessage = (failure != null) ? failure.getMessage() : null;
            String firstLine = (rawMessage != null) ? rawMessage.split("\n")[0] : "no message";
            Class<?> owner = resolveOwner(result);
            String entry = owner.getSimpleName() + "#" + result.getMethod().getMethodName()
                    + " FAILED: " + firstLine;
            failureSummariesByClass
                    .computeIfAbsent(owner, key -> Collections.synchronizedList(new ArrayList<>()))
                    .add(entry);

            methodLogger.error("Test failed: {}", result.getMethod().getMethodName());
        }

        try {
            DriverManager.quitDriver();
            methodLogger.info("WebDriver quit after test: {}", result.getMethod().getMethodName());
        } finally {
            ExtentManager.unload();
            ThreadContext.clearAll();
        }
    }

    /**
     * Runs once per test class. Writes only this class's failure summary. The
     * shared report is flushed once at suite end.
     */
    @AfterClass(alwaysRun = true)
    public void tearDownClass() {
        Logger classLogger = LogManager.getLogger(this.getClass());
        List<String> classFailures = failureSummariesByClass.remove(getClass());
        if (classFailures == null) {
            return;
        }

        List<String> entries;
        synchronized (classFailures) {
            entries = new ArrayList<>(classFailures);
        }
        if (entries.isEmpty()) {
            return;
        }
        appendFailureSummary(getClass(), entries, classLogger);
    }

    /**
     * Resolves the test class that owns a failure. The real class of the test
     * class is the concrete subclass, even when the test method is inherited.
     */
    private static Class<?> resolveOwner(ITestResult result) {
        if (result.getTestClass() != null && result.getTestClass().getRealClass() != null) {
            return result.getTestClass().getRealClass();
        }
        if (result.getMethod() != null && result.getMethod().getRealClass() != null) {
            return result.getMethod().getRealClass();
        }
        return BaseTest.class;
    }

    /**
     * Appends entries to the merged failure summary. Appends are serialized
     * across classes so parallel teardowns cannot interleave partial lines.
     */
    private static void appendFailureSummary(Class<?> owner, List<String> entries, Logger writeLogger) {
        String suiteName = System.getProperty("test.suite", "default");
        String mergedSummaryFile = failureSummaryFileName(suiteName);
        synchronized (summaryWriteLock) {
            try {
                File file = new File(mergedSummaryFile);
                File directory = file.getParentFile();
                if (directory != null) {
                    ensureDirectory(directory);
                }
                Files.write(file.toPath(), entries, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                writeLogger.info("Failure summary appended for {} ({} entries): {}",
                        owner.getSimpleName(), entries.size(), mergedSummaryFile);
            } catch (IOException e) {
                writeLogger.error("Failed to write to merged failure summary for {}", owner.getSimpleName(), e);
            }
        }
    }

    /**
     * Builds the per-browser failure summary path. Each browser container writes
     * its own file, so artifact collection cannot replace one summary with another.
     */
    private static String failureSummaryFileName(String suiteName) {
        String browser = ConfigReader.getProperty("browser", "chrome").toLowerCase();
        return "reports/" + suiteName + "-" + browser + "-failure-summary.txt";
    }

    private static void ensureDirectory(File directory) throws IOException {
        if (directory.isDirectory()) {
            return;
        }
        if (!directory.mkdirs() && !directory.isDirectory()) {
            throw new IOException("Failed to create directory: " + directory.getAbsolutePath());
        }
    }

    /**
     * Suite end: flushes the shared report and writes any failure summaries that
     * no class teardown claimed, so parallel classes cannot lose entries.
     */
    @AfterSuite(alwaysRun = true)
    public void tearDownSuite() {
        Logger suiteLogger = LogManager.getLogger(BaseTest.class);
        failureSummariesByClass.forEach((owner, classFailures) -> {
            if (failureSummariesByClass.remove(owner, classFailures)) {
                List<String> entries;
                synchronized (classFailures) {
                    entries = new ArrayList<>(classFailures);
                }
                if (!entries.isEmpty()) {
                    suiteLogger.warn(
                            "Failure summary for {} was unclaimed by its class teardown ({} entries); writing at suite end.",
                            owner.getSimpleName(), entries.size());
                    appendFailureSummary(owner, entries, suiteLogger);
                }
            }
        });
        if (extentReports != null) {
            extentReports.flush();
            suiteLogger.info("ExtentReports flushed to disk.");
        }
    }
}
