package com.demo.flightbooking.listeners;

import org.testng.IRetryAnalyzer;
import org.testng.ITestResult;
import org.testng.ITestNGMethod;

import com.demo.flightbooking.utils.ConfigReader;

import org.openqa.selenium.StaleElementReferenceException;
import org.openqa.selenium.ElementClickInterceptedException;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.ElementNotInteractableException;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Retry analyzer that retries transient infrastructure and timing failures
 * while avoiding retries for application defects.
 */
public class RetryAnalyzer implements IRetryAnalyzer {

    private static final Logger logger = LogManager.getLogger(RetryAnalyzer.class);
    private static final int MAX_RETRY_COUNT = resolveMaxRetryCount();

    // Track retry counts by invocation key; supports concurrent map access.
    private static final Map<String, Integer> retryCounts = new ConcurrentHashMap<>();

    // Per-JVM salt used only when hashing record component encodings.
    private static final byte[] RECORD_KEY_SALT = new byte[32];

    static {
        new SecureRandom().nextBytes(RECORD_KEY_SALT);
    }

    // Infrastructure/timing exceptions that benefit from retry
    // RULE: Only include exceptions where "running again can fix the problem"
    private static final Set<Class<? extends Throwable>> RETRYABLE_EXCEPTIONS = new HashSet<>(
            Arrays.asList(
                    StaleElementReferenceException.class, // DOM changes during execution
                    ElementClickInterceptedException.class, // UI element blocking
                    TimeoutException.class, // Network/timing issues
                    NoSuchElementException.class, // Element loading timing
                    ElementNotInteractableException.class // UI state timing
            ));

    // Application/logic exceptions and Session-level failures that should NOT be retried
    // RULE: Session/browser is dead OR it's a code bug — retry cannot help
    private static final Set<Class<? extends Throwable>> NON_RETRYABLE_EXCEPTIONS = new HashSet<>(
            Arrays.asList(
                    // Code/Logic issues
                    AssertionError.class, // Test logic failures
                    IllegalArgumentException.class, // Code issues
                    NullPointerException.class, // Programming errors
                    ClassCastException.class, // Type issues
                    NoSuchMethodException.class, // Missing methods
                    IndexOutOfBoundsException.class, // Data issues
                    IllegalStateException.class, // State issues
                    // Session/Browser killers — retry cannot help
                    org.openqa.selenium.NoSuchSessionException.class, // Browser is dead
                    org.openqa.selenium.SessionNotCreatedException.class, // Browser couldn't start
                    org.openqa.selenium.NoSuchWindowException.class // Window is closed
            ));

    @Override
    public boolean retry(ITestResult result) {
        String invocationKey = getInvocationKey(result);
        int currentRetryCount = retryCounts.getOrDefault(invocationKey, 0);

        // Get the throwable object first for defensive programming
        Throwable throwable = result.getThrowable();

        // Check for max retries with null-safe logging
        if (currentRetryCount >= MAX_RETRY_COUNT) {
            logFailure(result.getMethod().getMethodName(),
                    (throwable != null) ? throwable.getClass().getSimpleName() : "N/A",
                    "max retries reached");
            return false;
        }

        // The null check remains as a safeguard
        if (throwable == null) {
            return false;
        }

        String testMethodName = result.getMethod().getMethodName();

        // Check if this is a non-retryable application failure
        if (isNonRetryable(throwable)) {
            logDecision(testMethodName, throwable.getClass().getSimpleName(),
                    currentRetryCount, "non-retryable application failure");
            return false;
        }

        // Check if this is a retryable infrastructure issue (atomic increment)
        if (isRetryable(throwable)) {
            int newCount = tryIncrementRetryCount(invocationKey, MAX_RETRY_COUNT);
            if (newCount > 0) {
                logDecision(testMethodName, throwable.getClass().getSimpleName(),
                        newCount, "retryable infrastructure issue");
                return true;
            }
            // Race condition: another thread exhausted retries between
            // the fast-path check and the atomic increment
            logFailure(testMethodName, throwable.getClass().getSimpleName(),
                    "max retries reached");
            return false;
        }

        // Unknown exception - retry once to be safe (atomic increment, capped at 1)
        int newCount = tryIncrementRetryCount(invocationKey, 1);
        if (newCount > 0) {
            logDecision(testMethodName, throwable.getClass().getSimpleName(),
                    newCount, "unknown exception (retrying once)");
            return true;
        }

        logFailure(testMethodName, throwable.getClass().getSimpleName(),
                "unknown exception and max retries reached");
        return false;
    }
    
     /**
     * Read-only predicate for listeners to query retry intent without
     * mutating state. TestNG's own retry() call handles actual state changes.
     */
    public boolean willRetry(ITestResult result) {
        String invocationKey = getInvocationKey(result);
        int currentRetryCount = retryCounts.getOrDefault(invocationKey, 0);

        if (currentRetryCount >= MAX_RETRY_COUNT) {
            return false;
        }

        Throwable throwable = result.getThrowable();
        if (throwable == null) {
            return false;
        }

        if (isNonRetryable(throwable)) {
            return false;
        }

        return isRetryable(throwable) || currentRetryCount == 0;
    }

    /**
     * Checks if the exception (or its cause chain) is retryable
     */
    private boolean isRetryable(Throwable throwable) {
        return matchesExceptionType(throwable, RETRYABLE_EXCEPTIONS);
    }

    /**
     * Checks if the exception (or its cause chain) is non-retryable
     */
    private boolean isNonRetryable(Throwable throwable) {
        return matchesExceptionType(throwable, NON_RETRYABLE_EXCEPTIONS);
    }

    /**
     * Traverses the exception cause chain to find matches
     */
    private boolean matchesExceptionType(Throwable throwable, Set<Class<? extends Throwable>> exceptionTypes) {
        for (Throwable current = throwable; current != null; current = current.getCause()) {
            for (Class<? extends Throwable> exceptionType : exceptionTypes) {
                if (exceptionType.isAssignableFrom(current.getClass())) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Atomically increments the retry count for {@code invocationKey} when it is
     * below {@code maxRetries}. Returns -1 if the limit has already been reached.
     */
    private int tryIncrementRetryCount(String invocationKey, int maxRetries) {
        final int[] grantedCount = {-1};
        retryCounts.compute(invocationKey, (key, currentCount) -> {
            int count = (currentCount == null) ? 0 : currentCount;
            if (count >= maxRetries) {
                // Already at or beyond this category's limit — don't increment
                return count;
            }
            int newCount = count + 1;
            grantedCount[0] = newCount;
            return newCount;
        });
        return grantedCount[0];
    }

    /**
     * Generates a stable key for each test method invocation, used to track retry
     * counts for a logical test invocation (handles DataProvider scenarios).
     */
    private String getInvocationKey(ITestResult result) {
        ITestNGMethod method = result.getMethod();
        String className = method.getRealClass().getName();
        String methodName = method.getMethodName();
        return className + "#" + methodName + encodeParameters(result.getParameters());
    }

    /**
     * Encodes invocation parameters without the ambiguities of
     * {@code Arrays.toString}: text carries its runtime type and length, scalar
     * values carry a type tag, and containers carry their runtime type and are
     * encoded recursively.
     */
    private static String encodeParameters(Object[] parameters) {
        if (parameters == null) {
            return "~";
        }
        StringBuilder encoded = new StringBuilder("a").append(parameters.length).append('[');
        for (int i = 0; i < parameters.length; i++) {
            if (i > 0) {
                encoded.append(',');
            }
            encoded.append(encodeParameter(parameters[i]));
        }
        return encoded.append(']').toString();
    }

    private static String encodeParameter(Object value) {
        if (value == null) {
            return "~";
        }
        if (value.getClass().isRecord()) {
            return encodeRecord(value);
        }
        if (value instanceof CharSequence) {
            String text = value.toString();
            return "s" + value.getClass().getName() + ":" + text.length() + ":" + text;
        }
        if (value instanceof Boolean) {
            return ((Boolean) value) ? "z1" : "z0";
        }
        if (value instanceof Character) {
            return "c" + value;
        }
        if (value instanceof Byte) {
            return "y" + value;
        }
        if (value instanceof Short) {
            return "h" + value;
        }
        if (value instanceof Integer) {
            return "i" + value;
        }
        if (value instanceof Long) {
            return "l" + value;
        }
        if (value instanceof Float) {
            return "f" + value;
        }
        if (value instanceof Double) {
            return "d" + value;
        }
        if (value.getClass().isArray()) {
            int length = Array.getLength(value);
            StringBuilder encoded = new StringBuilder("a")
                    .append(value.getClass().getComponentType().getName())
                    .append(':').append(length).append('[');
            for (int i = 0; i < length; i++) {
                if (i > 0) {
                    encoded.append(',');
                }
                encoded.append(encodeParameter(Array.get(value, i)));
            }
            return encoded.append(']').toString();
        }
        if (value instanceof Iterable<?>) {
            StringBuilder encoded = new StringBuilder("e")
                    .append(value.getClass().getName()).append('[');
            boolean first = true;
            for (Object element : (Iterable<?>) value) {
                if (!first) {
                    encoded.append(',');
                }
                encoded.append(encodeParameter(element));
                first = false;
            }
            return encoded.append(']').toString();
        }
        if (value instanceof Map<?, ?>) {
            StringBuilder encoded = new StringBuilder("m")
                    .append(value.getClass().getName()).append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                if (!first) {
                    encoded.append(',');
                }
                encoded.append(encodeParameter(entry.getKey()))
                        .append('=')
                        .append(encodeParameter(entry.getValue()));
                first = false;
            }
            return encoded.append('}').toString();
        }
        String text = value.toString();
        return "o" + value.getClass().getName() + ":" + text.length() + ":" + text;
    }

    private static String encodeRecord(Object value) {
        Class<?> type = value.getClass();
        StringBuilder components = new StringBuilder();

        for (RecordComponent component : type.getRecordComponents()) {
            Method accessor = component.getAccessor();
            try {
                if (!accessor.trySetAccessible()) {
                    throw new IllegalStateException(
                            "Cannot access record component: " + component.getName());
                }
                String encoded = encodeParameter(accessor.invoke(value));
                components.append(encoded.length()).append(':').append(encoded);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(
                        "Cannot read record component: " + component.getName(), e);
            }
        }

        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            sha256.update(RECORD_KEY_SALT);
            byte[] hash = sha256.digest(components.toString().getBytes(StandardCharsets.UTF_8));
            return "r" + type.getName() + ":" + HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    private void logDecision(String testMethod, String exceptionType, int attemptCount, String reason) {
        String status = attemptCount > 0 ? "RETRY" : "SKIP";
        logger.info("[{}] {} - {} ({}, retry {}/{})",
                testMethod, reason, exceptionType, status, attemptCount, MAX_RETRY_COUNT);
    }

    private void logFailure(String testMethod, String exceptionType, String reason) {
        logger.error("[{}] Not retrying - {}: {}", testMethod, reason, exceptionType);
    }

    /**
     * Resolves the {@code test.retry.maxcount} budget. Missing or invalid values
     * default to one retry.
     */
    private static int resolveMaxRetryCount() {
        String raw = ConfigReader.getProperty("test.retry.maxcount");
        if (raw == null || raw.isBlank()) {
            logger.warn("'test.retry.maxcount' is missing or blank. Defaulting to 1 retry.");
            return 1;
        }

        final int configured;
        try {
            configured = Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            logger.warn("'test.retry.maxcount'='{}' is not a valid integer. Defaulting to 1 retry.", raw);
            return 1;
        }

        if (configured < 0) {
            logger.warn("'test.retry.maxcount'={} is negative. Defaulting to 1 retry.", configured);
            return 1;
        }

        logger.info("Retry budget (test.retry.maxcount) resolved to {}.", configured);
        return configured;
    }
}