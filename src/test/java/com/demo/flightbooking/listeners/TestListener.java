package com.demo.flightbooking.listeners;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

import com.demo.flightbooking.utils.DriverManager;
import com.demo.flightbooking.utils.ScreenshotUtils;
import org.openqa.selenium.WebDriver;
import org.testng.IAnnotationTransformer;
import org.testng.ITestListener;
import org.testng.ITestResult;
import org.testng.annotations.ITestAnnotation;

import com.aventstack.extentreports.ExtentTest;
import com.aventstack.extentreports.Status;
import com.demo.flightbooking.utils.ExtentManager;

/**
 * A TestNG listener class that implements ITestListener.
 * Listeners allow you to execute custom code in response to TestNG events,
 * such as when a test starts, passes, or fails. This is useful for custom
 * logging, reporting, or integrating with other tools.
 */
public class TestListener implements ITestListener, IAnnotationTransformer {

	@Override
	@SuppressWarnings({ "rawtypes" })
	public void transform(ITestAnnotation annotation, Class testClass, Constructor testConstructor, Method testMethod) {
		// Scope retries to UI tests only
		Class<?> owner = testClass;
		if (owner == null && testMethod != null) {
			owner = testMethod.getDeclaringClass();
		}
		if (owner == null && testConstructor != null) {
			owner = testConstructor.getDeclaringClass();
		}
		if (owner == null || !isUiTestPackage(owner.getPackageName())) {
			return;
		}
		annotation.setRetryAnalyzer(RetryAnalyzer.class);
	}

	private static boolean isUiTestPackage(String packageName) {
		return packageName.equals("com.demo.flightbooking.tests")
				|| packageName.startsWith("com.demo.flightbooking.tests.");
	}

	@Override
	public void onTestStart(ITestResult result) {
		ExtentTest test = ExtentManager.getTest();
		if (test != null) {
			test.log(Status.INFO, "Test Started: " + result.getMethod().getMethodName());
		}
	}

	@Override
	public void onTestSuccess(ITestResult result) {
		ExtentTest test = ExtentManager.getTest();
		if (test != null) {
			test.log(Status.PASS, "Test Passed: " + result.getMethod().getMethodName());
		}
	}

	@Override
	public void onTestFailure(ITestResult result) {
		// Check if retry analyzer will retry this failure — suppress intermediate reports
		Object analyzer = result.getMethod().getRetryAnalyzer(result);

		if (analyzer instanceof RetryAnalyzer retryAnalyzer
				&& retryAnalyzer.willRetry(result)) {
			return; // Suppress intermediate failure — only report final attempt
		}

		// Only process final failures (after all retries exhausted)
		ExtentTest test = ExtentManager.getTest();
		if (test != null) {
			test.log(Status.FAIL, "Test failed: " + result.getThrowable());
		}

		// Capture screenshot only if an existing WebDriver session is available
		try {
			if (DriverManager.hasDriver()) {
				WebDriver driver = DriverManager.getExistingDriver();

				String screenshotPath = ScreenshotUtils.captureScreenshot(
						driver,
						result.getMethod().getMethodName());

				if (test != null) {
					if (screenshotPath != null) {
						test.addScreenCaptureFromPath(
								"../screenshots/" + new java.io.File(screenshotPath).getName());
					} else {
						test.log(Status.WARNING,
								"No screenshot available for failed test: "
										+ result.getMethod().getMethodName());
					}
				}
			} else if (test != null) {
				test.log(Status.WARNING,
						"No active WebDriver session available; screenshot capture skipped.");
			}
		} catch (Exception e) {
			if (test != null) {
				test.log(Status.WARNING,
						"Screenshot capture failed: " + e.getMessage());
			}
		}
	}

	@Override
	public void onTestSkipped(ITestResult result) {
		ExtentTest test = ExtentManager.getTest();
		if (test != null) {
			if (result.wasRetried()) {
				test.log(Status.WARNING, "Test Retried: " + result.getMethod().getMethodName());
			} else {
				test.log(Status.SKIP, "Test Skipped: " + result.getMethod().getMethodName());
			}
		}
	}
}