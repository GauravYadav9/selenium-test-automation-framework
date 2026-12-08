package com.demo.flightbooking.utils;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Locale;
import java.util.Properties;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.demo.flightbooking.enums.EnvironmentType;

/**
 * A utility class to read configuration settings.
 * It uses a priority-based lookup to allow runtime overrides:
 * 1. Java System Property (e.g., -Dbrowser=firefox)
 * 2. config.properties file
 * 3. A hardcoded default (if provided)
 */
public class ConfigReader {

    private static final Logger logger = LogManager.getLogger(ConfigReader.class);
    private static final Properties properties = new Properties();
    // Loads 'config.properties' from 'src/main/resources' or 'src/test/resources'
    private static final String CONFIG_FILE = System.getProperty("configFile", "config/config.properties");

    private ConfigReader() {
        // Utility class — prevent instantiation
    }

    /**
     * Static block to load the properties file when the class is initialized.
     */
    static {
        try (InputStream stream = ConfigReader.class.getClassLoader().getResourceAsStream(CONFIG_FILE)) {
            if (stream == null) {
                throw new IllegalStateException("Configuration file not found: " + CONFIG_FILE);
            }
            properties.load(stream);
            logger.info("Configuration successfully loaded from: {}", CONFIG_FILE);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load configuration file: " + CONFIG_FILE, e);
        }
    }

    /**
     * Resolves a property from JVM system properties, then
     * {@code config.properties}, then the supplied default. Returned values
     * are trimmed; {@code null} is preserved when no value or default exists.
     *
     * @param key the property key.
     * @param defaultValue fallback value if neither source contains the key.
     * @return the trimmed value, or {@code null} if not found.
     */
    private static String getPropertyFromSources(String key, String defaultValue) {
        String value = System.getProperty(key);
        if (value != null) {
            logger.debug("Overriding property '{}' with System Property: '{}'", key, value);
            return value.trim();
        }
        String fileValue = properties.getProperty(key, defaultValue);
        return fileValue != null ? fileValue.trim() : null;
    }

    /**
     * Retrieves a property value by its key.
     *
     * @param key The key of the property to retrieve.
     * @return The property value as a String, or null if not found.
     */
    public static String getProperty(String key) {
        String value = getPropertyFromSources(key, null);
        if (value == null) {
            logger.warn("Property not found: {} (and no default was set)", key);
        }
        return value;
    }

    /**
     * Retrieves a property value by its key, returning a default if not found.
     *
     * @param key The key of the property to retrieve.
     * @param defaultValue The default value to return if the key is not found.
     * @return The property value as a String.
     */
    public static String getProperty(String key, String defaultValue) {
        return getPropertyFromSources(key, defaultValue);
    }

    /**
     * Retrieves a property value and converts it to an integer.
     * Returns 0 if the key is not found or the value is not a valid integer.
     *
     * @param key the property key to retrieve.
     * @return the property value as an {@code int}, or 0 on parse failure.
     */
    public static int getPropertyAsInt(String key) {
        String value = getProperty(key, "0");
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            logger.error("Property '{}' value '{}' is not a valid integer. Defaulting to 0.", key, value, e);
            return 0;
        }
    }

    /**
     * Resolves the target application URL from the {@code -Denv} system property.
     * If {@code -Denv} is not set, the default {@code application.url} is used,
     * even when an {@code env} key exists in config.properties.
     *
     * @return the target application URL.
     * @throws IllegalArgumentException if the environment name is invalid.
     * @throws IllegalStateException if the environment URL is missing.
     */
    public static String getApplicationUrl() {
        String env = System.getProperty("env");
        if (env == null || env.trim().isEmpty()) {
            logger.info("No 'env' system property provided. Using default 'application.url'.");
            return getProperty("application.url", "https://blazedemo.com/");
        }

        EnvironmentType environmentType;
        try {
            environmentType = EnvironmentType.valueOf(env.toUpperCase(Locale.ENGLISH).trim());
            logger.info("Running tests on environment: {}", environmentType);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "Invalid environment specified: '" + env + "'. Valid: " + Arrays.toString(EnvironmentType.values()), e);
        }

        String propertyKey = environmentType.name().toLowerCase(Locale.ENGLISH) + ".url";
        String url = getProperty(propertyKey);

        if (url == null || url.isEmpty()) {
            throw new IllegalStateException("URL for environment '" + environmentType + "' not found in config.properties for key '" + propertyKey + "'");
        }
        return url;
    }
}
