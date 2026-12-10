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
    private static final int MAX_RETRY_COUNT = ConfigReader.getPropertyAsInt("test.retry.maxcount");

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
     * Atomically checks if the retry count for the given invocation key is below
     * the specified maximum, and if so, increments it. Uses ConcurrentHashMap.compute()
     * to ensure the read-check-increment is one indivisible operation per key.
     *
     * <p>The maxRetries parameter allows different retry policies per exception category:
     * retryable exceptions use the configured MAX_RETRY_COUNT, while unknown exceptions
     * are capped at 1 regardless of the configured maximum.</p>
     *
     * @param invocationKey stable key used to track retry counts for a logical test invocation
     * @param maxRetries    the maximum retries allowed for this exception category
     * @return the new retry count after increment, or -1 if the limit was already reached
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
}