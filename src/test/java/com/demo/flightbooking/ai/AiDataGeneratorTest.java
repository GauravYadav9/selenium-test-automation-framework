package com.demo.flightbooking.ai;

import com.opencsv.CSVReader;
import com.opencsv.exceptions.CsvValidationException;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Tests for AiDataGenerator's CSV pipeline using the actual SUT.
 *
 * Injects a stub PassengerDataService that returns canned data,
 * then verifies the real generate() method produces valid CSV output
 * with correct header, field count, sanitization, and schema compatibility.
 */
public class AiDataGeneratorTest {

    private static final String TEST_OUTPUT_FILE = "test-ai-output.csv";

    /**
     * Verifies that AiDataGenerator.generate() produces a valid CSV file with
     * correct header and field count when given mock LLM data.
     */
    @Test
    public void testGenerateCsvProducesValidSchema() throws IOException {
        Path outputPath = null;
        try {
            // Given: a generator backed by a stub service returning canned data
            List<PassengerDataService.PassengerData> mockData = List.of(
                    new PassengerDataService.PassengerData(
                            "Paris", "Rome", "Test", "User", "123 Main St",
                            "TestCity", "TS", "12345", "Visa", "4111111111111111",
                            "06", "2027", "Test User", 30, "Male"
                    ),
                    new PassengerDataService.PassengerData(
                            "Boston", "London", "Edge", "Case", "456 Oak Ave",
                            "EdgeCity", "EC", "99999", "MasterCard", "5500000000000004",
                            "12", "2028", "Edge Case", 18, "Female"
                    )
            );

            AiDataGenerator generator = new AiDataGenerator((count, scenario) -> mockData);

            // When: generate CSV through the real SUT pipeline
            outputPath = generator.generate(2, "test scenario", TEST_OUTPUT_FILE);

            // Then: CSV file exists
            Assert.assertTrue(Files.exists(outputPath),
                    "Generated CSV file should exist at: " + outputPath);

            try (BufferedReader reader = new BufferedReader(new FileReader(outputPath.toFile()))) {
                // Verify header matches expected schema
                String header = reader.readLine();
                Assert.assertEquals(header,
                        "origin,destination,firstName,lastName,address,city,state,zipCode," +
                                "cardType,cardNumber,month,year,cardName,age,gender",
                        "CSV header must match Passenger record schema");

                // Verify each data row has exactly 15 fields
                String line;
                int rowCount = 0;
                while ((line = reader.readLine()) != null) {
                    String[] fields = line.split(",", -1);
                    Assert.assertEquals(fields.length, 15,
                            "Each CSV row must have exactly 15 fields. Row: " + line);
                    rowCount++;
                }

                Assert.assertEquals(rowCount, 2,
                        "CSV should have exactly 2 data rows");
            }
        } finally {
            if (outputPath != null) {
                Files.deleteIfExists(outputPath);
            }
        }
    }

    /**
     * Verifies that generated CSV data fields are correctly sanitized
     * and compatible with CsvDataProvider's Passenger record mapping.
     */
    @Test
    public void testGeneratedCsvIsCompatibleWithPassengerRecord() throws IOException {
        Path outputPath = null;
        try {
            // Given: mock data with edge-case characters
            List<PassengerDataService.PassengerData> mockData = List.of(
                    new PassengerDataService.PassengerData(
                            "Portland", "Buenos Aires", "Maria", "O'Connor", "789 Pine Rd",
                            "Springfield", "IL", "62704", "American Express", "3714496353984312",
                            "01", "2026", "Maria O'Connor", 42, "Female"
                    )
            );

            AiDataGenerator generator = new AiDataGenerator((count, scenario) -> mockData);

            // When: generate CSV through the real SUT
            outputPath = generator.generate(1, "compatibility test", TEST_OUTPUT_FILE);

            // Then: verify field content after sanitization
            try (BufferedReader reader = new BufferedReader(new FileReader(outputPath.toFile()))) {
                reader.readLine(); // skip header
                String line = reader.readLine();
                String[] fields = line.split(",", -1);

                Assert.assertEquals(fields[0].trim(), "Portland", "origin (index 0)");
                Assert.assertEquals(fields[1].trim(), "Buenos Aires", "destination (index 1)");
                Assert.assertEquals(fields[2].trim(), "Maria", "firstName (index 2)");
                Assert.assertEquals(fields[3].trim(), "O'Connor", "lastName (index 3)");
                Assert.assertEquals(fields[13].trim(), "42", "age (index 13) must be parseable as int");
                Assert.assertEquals(fields[14].trim(), "Female", "gender (index 14)");

                // Verify age is parseable
                int age = Integer.parseInt(fields[13].trim());
                Assert.assertTrue(age >= 18 && age <= 99, "Age should be between 18 and 99");
            }
        } finally {
            if (outputPath != null) {
                Files.deleteIfExists(outputPath);
            }
        }
    }

    /**
     * Verifies that commas and line breaks are sanitized so the generated CSV
     * remains a single 15-field row. Also verifies that quotation marks remain
     * unchanged in the raw output and that OpenCSV can read the row structure.
     */
    @Test
    public void testGenerateCsvSanitizesSpecialCharacters() throws IOException, CsvValidationException {
        Path outputPath = null;
        try {
            String expectedHeader = "origin,destination,firstName,lastName,address,city,state,zipCode," +
                    "cardType,cardNumber,month,year,cardName,age,gender";
            List<PassengerDataService.PassengerData> mockData = List.of(
                    new PassengerDataService.PassengerData(
                            "New,York", "Line\nBreak", "Carriage\rReturn", "Both\r\nBreaks",
                            "Quote \"Here\"", "SafeCity", "ST", "12345", "Visa", "4111111111111111",
                            "06", "2027", "Test User", 30, "Male"
                    )
            );

            AiDataGenerator generator = new AiDataGenerator((count, scenario) -> mockData);

            outputPath = generator.generate(1, "special characters", TEST_OUTPUT_FILE);

            List<String> lines = Files.readAllLines(outputPath);
            Assert.assertEquals(lines.size(), 2,
                    "Generated CSV should contain one header row and one data row");
            Assert.assertEquals(lines.get(0), expectedHeader,
                    "CSV header must match Passenger record schema");

            String[] fields = lines.get(1).split(",", -1);
            Assert.assertEquals(fields.length, 15,
                    "Data row must have exactly 15 fields");
            Assert.assertEquals(fields[0], "New York",
                    "Comma should be replaced with a space");
            Assert.assertEquals(fields[1], "Line Break",
                    "LF should be replaced with a space");
            Assert.assertEquals(fields[2], "Carriage Return",
                    "CR should be replaced with a space");
            Assert.assertEquals(fields[3], "Both Breaks",
                    "CRLF should be replaced with a single space");
            Assert.assertEquals(fields[4], "Quote \"Here\"",
                    "Quotation marks should remain unchanged");

            try (CSVReader csvReader = new CSVReader(Files.newBufferedReader(outputPath))) {
                Assert.assertEquals(csvReader.readNext(), expectedHeader.split(",", -1),
                        "OpenCSV should read the expected header");
                String[] row = csvReader.readNext();
                Assert.assertNotNull(row, "OpenCSV should read one data row");
                Assert.assertEquals(row.length, 15,
                        "OpenCSV should read exactly 15 fields");
                Assert.assertEquals(row[0], "New York");
                Assert.assertEquals(row[1], "Line Break");
                Assert.assertEquals(row[2], "Carriage Return");
                Assert.assertEquals(row[3], "Both Breaks");
                Assert.assertNull(csvReader.readNext(),
                        "Generated CSV should contain no additional rows");
            }
        } finally {
            if (outputPath != null) {
                Files.deleteIfExists(outputPath);
            }
        }
    }
}
