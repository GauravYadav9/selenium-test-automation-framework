package com.demo.flightbooking.ai;

import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

/**
 * Unit tests for AI test summary generation.
 *
 * Verifies that summary input is masked before reaching TestSummaryService and
 * that report output uses the configured path without touching the default
 * report path.
 */
public class AiTestSummaryGeneratorTest {

    private static final String STUB_SUMMARY = "stub summary";

    private Path tempDir;

    @AfterMethod(alwaysRun = true)
    public void cleanUp() throws IOException {
        if (tempDir != null && Files.exists(tempDir)) {
            try (Stream<Path> paths = Files.walk(tempDir)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                });
            }
        }
    }

    @Test
    public void testGenerateSummary_masksSensitiveValuesBeforeServiceCall() throws IOException {
        tempDir = Files.createTempDirectory("ai-summary-single-");
        Path reportsDir = tempDir.resolve("surefire-reports");
        Files.createDirectories(reportsDir);
        Path reportPath = tempDir.resolve("ai-summary-report.md");

        String xml = """
                <testng-results>
                  <test-method name="PaymentTest" status="FAIL">
                    <exception>
                      <message>Card: 4111111111111111 cvv=123 api_key=abcdefghijklmnopqrstuvwx</message>
                    </exception>
                  </test-method>
                </testng-results>
                """;
        Path xmlFile = reportsDir.resolve("testng-results.xml");
        Files.writeString(xmlFile, xml);

        Path defaultReport = Paths.get("target", "ai-summary-report.md");
        boolean defaultExisted = Files.exists(defaultReport);
        byte[] defaultContentBefore = defaultExisted ? Files.readAllBytes(defaultReport) : null;

        AtomicReference<String> capturedTestData = new AtomicReference<>();
        TestSummaryService service = testData -> {
            capturedTestData.set(testData);
            return STUB_SUMMARY;
        };

        AiTestSummaryGenerator generator = new AiTestSummaryGenerator(service, reportsDir, reportPath);
        Path returnedReport = generator.generateSummary();

        String captured = capturedTestData.get();
        Assert.assertNotNull(captured, "Summary service should receive test data");
        Assert.assertFalse(captured.contains("4111111111111111"),
                "Raw card number must not reach the service");
        Assert.assertFalse(captured.contains("cvv=123"),
                "Raw CVV must not reach the service");
        Assert.assertFalse(captured.contains("abcdefghijklmnopqrstuvwx"),
                "Raw API key must not reach the service");
        Assert.assertTrue(captured.contains("****-****-****-****"),
                "Masked card placeholder should be present");
        Assert.assertTrue(captured.contains("cvv=****"),
                "Masked CVV placeholder should be present");
        Assert.assertTrue(captured.contains("api_key=****"),
                "Masked API-key placeholder should be present");
        Assert.assertTrue(captured.contains("<testng-results>"),
                "XML structure should be preserved");
        Assert.assertTrue(captured.contains("PaymentTest"),
                "Non-sensitive test name should be preserved");

        Assert.assertEquals(Files.readString(xmlFile), xml,
                "Raw XML fixture on disk must remain unchanged");
        Assert.assertEquals(returnedReport, reportPath,
                "Generator should return the configured report path");
        Assert.assertTrue(Files.exists(reportPath),
                "Configured report file should be written");
        Assert.assertTrue(Files.readString(reportPath).contains(STUB_SUMMARY),
                "Report should contain the stub summary");
        assertDefaultReportUnchanged(defaultReport, defaultExisted, defaultContentBefore);
    }

    @Test
    public void testGenerateSummary_masksConcatenatedInputAcrossFiles() throws IOException {
        tempDir = Files.createTempDirectory("ai-summary-concat-");
        Path reportsDir = tempDir.resolve("surefire-reports");
        Files.createDirectories(reportsDir);
        Path reportPath = tempDir.resolve("ai-summary-report.md");

        String xmlOne = """
                <testng-results>
                  <test-method name="PaymentTest" status="FAIL">
                    <exception>
                      <message>Card: 4111111111111111 cvv=123 api_key=abcdefghijklmnopqrstuvwx</message>
                    </exception>
                  </test-method>
                </testng-results>
                """;
        String xmlTwo = """
                <testng-results>
                  <test-method name="RefundTest" status="FAIL">
                    <exception>
                      <message>Card: 5555555555554444 cvc=456 token=zyxwvutsrqponmlkjihgfedcba</message>
                    </exception>
                  </test-method>
                </testng-results>
                """;
        Path fileOne = reportsDir.resolve("suite-one.xml");
        Path fileTwo = reportsDir.resolve("suite-two.xml");
        Files.writeString(fileOne, xmlOne);
        Files.writeString(fileTwo, xmlTwo);

        Path defaultReport = Paths.get("target", "ai-summary-report.md");
        boolean defaultExisted = Files.exists(defaultReport);
        byte[] defaultContentBefore = defaultExisted ? Files.readAllBytes(defaultReport) : null;

        AtomicReference<String> capturedTestData = new AtomicReference<>();
        TestSummaryService service = testData -> {
            capturedTestData.set(testData);
            return STUB_SUMMARY;
        };

        AiTestSummaryGenerator generator = new AiTestSummaryGenerator(service, reportsDir, reportPath);
        Path returnedReport = generator.generateSummary();

        String captured = capturedTestData.get();
        Assert.assertNotNull(captured, "Summary service should receive concatenated test data");
        Assert.assertFalse(captured.contains("4111111111111111"),
                "Raw card number from first file must not reach the service");
        Assert.assertFalse(captured.contains("5555555555554444"),
                "Raw card number from second file must not reach the service");
        Assert.assertFalse(captured.contains("cvv=123"),
                "Raw CVV from first file must not reach the service");
        Assert.assertFalse(captured.contains("cvc=456"),
                "Raw CVC from second file must not reach the service");
        Assert.assertFalse(captured.contains("abcdefghijklmnopqrstuvwx"),
                "Raw API key from first file must not reach the service");
        Assert.assertFalse(captured.contains("zyxwvutsrqponmlkjihgfedcba"),
                "Raw token from second file must not reach the service");
        Assert.assertEquals(countOccurrences(captured, "****-****-****-****"), 2,
                "Both card numbers should be masked");
        Assert.assertTrue(captured.contains("cvv=****"),
                "Masked CVV from first file should be present");
        Assert.assertTrue(captured.contains("cvc=****"),
                "Masked CVC from second file should be present");
        Assert.assertTrue(captured.contains("api_key=****"),
                "Masked API key from first file should be present");
        Assert.assertTrue(captured.contains("token=****"),
                "Masked token from second file should be present");
        Assert.assertTrue(captured.contains("PaymentTest"),
                "Non-sensitive test name from first file should be preserved");
        Assert.assertTrue(captured.contains("RefundTest"),
                "Non-sensitive test name from second file should be preserved");
        Assert.assertTrue(captured.contains("<testng-results>"),
                "XML structure should be preserved across concatenated input");

        Assert.assertEquals(Files.readString(fileOne), xmlOne,
                "Raw first XML fixture on disk must remain unchanged");
        Assert.assertEquals(Files.readString(fileTwo), xmlTwo,
                "Raw second XML fixture on disk must remain unchanged");
        Assert.assertEquals(returnedReport, reportPath,
                "Generator should return the configured report path");
        Assert.assertTrue(Files.exists(reportPath),
                "Configured report file should be written");
        Assert.assertTrue(Files.readString(reportPath).contains(STUB_SUMMARY),
                "Report should contain the stub summary");
        assertDefaultReportUnchanged(defaultReport, defaultExisted, defaultContentBefore);
    }

    private static void assertDefaultReportUnchanged(Path defaultReport, boolean existed, byte[] before)
            throws IOException {
        if (existed) {
            Assert.assertTrue(Files.exists(defaultReport),
                    "Existing default summary report must remain present");
            Assert.assertTrue(Arrays.equals(Files.readAllBytes(defaultReport), before),
                    "Existing default summary report must remain unchanged");
        } else {
            Assert.assertFalse(Files.exists(defaultReport),
                    "Default summary report must not be created");
        }
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) != -1) {
            count++;
            index += needle.length();
        }
        return count;
    }
}
