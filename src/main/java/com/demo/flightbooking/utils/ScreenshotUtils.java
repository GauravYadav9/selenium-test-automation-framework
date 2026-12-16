package com.demo.flightbooking.utils;

import org.apache.commons.io.FileUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;

import java.io.File;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Utility class for capturing browser screenshots.
 */
public class ScreenshotUtils {

    private static final Logger logger = LogManager.getLogger(ScreenshotUtils.class);
    private static final DateTimeFormatter TIMESTAMP_FORMATTER =
            DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS");
    private static final AtomicLong CAPTURE_SEQUENCE = new AtomicLong();
    private static final String SCREENSHOT_DIR = "reports/screenshots/";

    private ScreenshotUtils() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Captures a screenshot of the current browser window and saves it to a file.
     * The screenshot is saved in the 'reports/screenshots' directory with a
     * unique name based on the browser, test name, timestamp, thread and
     * capture sequence.
     *
     * @param driver   The WebDriver instance.
     * @param testName The name of the test for which the screenshot is being taken.
     * @return The relative path to the saved screenshot file, or {@code null}
     *         when the screenshot could not be captured or saved.
     */
    public static String captureScreenshot(WebDriver driver, String testName) {
        File dir = new File(SCREENSHOT_DIR);
        try {
            ensureDirectory(dir);
        } catch (IOException | SecurityException e) {
            logger.warn("Failed to create screenshot directory: {}", SCREENSHOT_DIR, e);
            return null;
        }

        String browser = ConfigReader.getProperty("browser", "chrome");
        String timestamp = LocalDateTime.now().format(TIMESTAMP_FORMATTER);
        String threadId = String.valueOf(Thread.currentThread().threadId());
        String fileName = buildFileName(browser, testName, timestamp, threadId);
        String relativePath = "screenshots/" + fileName;
        String fullPath = SCREENSHOT_DIR + fileName;

        File srcFile;
        try {
            srcFile = ((TakesScreenshot) driver).getScreenshotAs(OutputType.FILE);
        } catch (RuntimeException e) {
            logger.warn("Failed to capture screenshot for {}", testName, e);
            return null;
        }

        try {
            FileUtils.copyFile(srcFile, new File(fullPath));
            logger.info("Screenshot saved: {}", fullPath);
        } catch (IOException e) {
            logger.warn("Failed to save screenshot to {}", fullPath, e);
            return null;
        }

        // Only return the relative path
        return relativePath.replace("\\", "/"); // important for Windows
    }

    private static void ensureDirectory(File directory) throws IOException {
        if (directory.isDirectory()) {
            return;
        }
        if (!directory.mkdirs() && !directory.isDirectory()) {
            throw new IOException("Failed to create directory: " + directory.getAbsolutePath());
        }
    }

    private static String buildFileName(String browser, String testName, String timestamp, String threadId) {
        return browser + "_" + testName + "_" + timestamp + "_" + threadId + "_"
                + CAPTURE_SEQUENCE.incrementAndGet() + ".png";
    }
}
