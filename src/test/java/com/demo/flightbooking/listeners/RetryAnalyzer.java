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
            return false; // No exception, don't retry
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
        String parameters = Arrays.toString(result.getParameters());
        return className + "#" + methodName + parameters;
    }

    /**
     * Logs retry decisions
     */
    private void logDecision(String testMethod, String exceptionType, int attemptCount, String reason) {
        String status = attemptCount > 0 ? "RETRY" : "SKIP";
        logger.info("[{}] {} - {} ({}, retry {}/{})",
                testMethod, reason, exceptionType, status, attemptCount, MAX_RETRY_COUNT);
    }

    /**
     * Logs final retry decisions
     */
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