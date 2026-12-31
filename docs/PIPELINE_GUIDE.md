# Flight Booking Pipeline Guide

## 1. Overview

This document outlines the policies, behaviors, and operational procedures for the Flight Booking test automation pipeline. It serves as the single source of truth for understanding and working with the CI/CD process effectively.

## 2. Core Concepts & Policies

### Branching Strategy

- **main**: Production branch. All code must pass review and regression tests before merging.
- **enhancements**: A pre-production branch for integrating major features.
- **feature/*** **and** **bugfix/***: Short-lived branches for isolated feature development and defect fixes before integration into `enhancements`.

### Build Failure Conditions

- **FAILURE (Red)**: The build is marked as failed. This occurs when:
  - A critical infrastructure or script error occurs in any stage (build stops immediately).
  - Test failures exceed the quality gate threshold on a production-candidate branch (`main`, `enhancements`); after all tests complete, the `UNSTABLE` result is converted to `FAILURE`.
- **UNSTABLE (Yellow)**: Test failures exceed the configured quality gate threshold on other test-running branches (`feature/*`, `bugfix/*`, `improvements`). These builds remain `UNSTABLE`, allowing development to continue while clearly surfacing test issues.

### Test Execution Strategy

- **smoke suite**: A small set of critical-path tests. Runs by default on configured pipeline branches; other branches skip the pipeline stages.
- **regression suite**: A comprehensive suite of all tests. Intended to be run on protected branches before a release.
- **unit suite**: 23 unit tests for framework utilities and AI components (`MaskingUtilTest`, `AiFailureAnalyzerTest`, `AiDataGeneratorTest`, `AiTestSummaryGeneratorTest`, `AiModelFactoryTest`). Runs in the `Unit Tests` stage before the Grid starts; no browser is required.
- **known-limitations suite**: Documents a known limitation of the shared BlazeDemo application. Not part of smoke, regression, or normal Jenkins builds; expected to fail while the limitation persists.
- **Parallel Execution**: Cross-browser execution is achieved via Jenkins parallel stages, where each browser runs in a separate Docker container connected to the same Selenium Grid.

### Pipeline Execution Flow

1. **Determine Suite** — Selects smoke or regression based on branch and parameters
2. **Build Agent Image** — Conditionally rebuilds the Docker agent image if dependency or Dockerfile changes are detected; skips if current
3. **Unit Tests** — Runs the `unit` suite (23 tests) in the prewarmed agent image; a non-zero Maven exit fails the stage before the Grid starts
4. **Initialize & Start Grid** — Creates the branch-scoped Docker network (`selenium-grid-${BRANCH_NAME}`), starts Selenium Grid, validates health.
5. **Approval Gate** — Optional manual approval for regression on protected branches
6. **Parallel Tests** — Chrome and Firefox execute simultaneously in separate containers
7. **Artifact Isolation** — Per-browser surefire reports are isolated (POM binding + bash mv); per-browser logs are renamed and stashed
8. **Report Aggregation** — Surefire XMLs from both browsers are unstashed to distinct paths; per-browser logs are concatenated into a single `automation.log` for AI context
9. **Quality Gate** — Evaluates aggregated test results against threshold
10. **AI Analysis** — Optional, non-blocking failure analysis (branch-gated)
11. **Notifications** — Email sent on status changes; optional Qase reporting is attempted only when enabled on production-candidate branches, with separate reporting status
12. **Cleanup** — Best-effort Grid shutdown and container removal; the external network and Jenkins workspace are not removed post-run.

## 3. Pipeline Features

### Scheduled Runs (Nightly Regression)

Nightly regression is scheduled on **`main` only** using the Declarative `triggers` block:

```groovy
triggers {
    cron(env.BRANCH_NAME == 'main' ? 'H 2 * * *' : '')
}
```

- `main` registers the `H 2 * * *` timer (once per day during the 02:00 UTC hour; Jenkins uses the controller timezone, observed as `Etc/UTC`).
- `enhancements`, `feature/*`, `bugfix/*`, and `improvements` receive an empty schedule and remain manual-only.
- Manual runs and parameter-driven suite selection are unchanged: timer-triggered runs on `main` map to `regression` through `determineTestSuite()`, while manual runs use `SUITE_NAME` (default `smoke`).
- The controller's multibranch folder scan (`PeriodicFolderTrigger`, observed as `H H/4 * * *`) is separate from this build schedule and is unchanged.

**Stale trigger cleanup after promotion:** Jenkins applies Declarative `triggers` when a branch job runs the updated `Jenkinsfile`; pushing the change alone does not rewrite existing branch job triggers. If `enhancements` previously ran the old unconditional cron, its `TimerTrigger` can remain until that branch runs the updated `Jenkinsfile` once or the old trigger is cleared. After promotion, verify from Jenkins that `main` has `TimerTrigger` (`H 2 * * *`) and `enhancements` has no active timer (an empty-spec `TimerTrigger` or no trigger), then record the result. The empty-schedule behaviour is not live-verified yet.

### Manual Triggers & Parameters

The following parameters are available when running a build manually in Jenkins:

| Parameter | Options | Description |
|-----------|---------|-------------|
| SUITE_NAME | smoke, regression | Selects the TestNG suite to execute. |
| TARGET_ENVIRONMENT | QA, STAGING, PRODUCTION | Specifies the test environment configuration to use. |
| MANUAL_APPROVAL | true, false | If true, pauses the pipeline for manual approval before running regression tests on protected branches. |
| ENABLE_QASE | true, false | Optional Qase reporting switch. Default is false; when false or absent, no Qase API calls or credentials are used. When true on production-candidate branches, reporting is attempted and its status is recorded separately from the Jenkins build result. |
| QUALITY_GATE_THRESHOLD | 0, 1, 2, 5 | Maximum number of test failures allowed before the quality gate fails. Default is 0 (zero tolerance). |
| FAIL_ON_NO_TESTS | true, false | If true, marks the build as UNSTABLE when no test results are found. Default is true. |

### Quality Gate Enforcement

The pipeline includes an automated quality gate that validates test results after every run:

- **Threshold-Based Enforcement**: Configurable via `QUALITY_GATE_THRESHOLD` parameter (0, 1, 2, or 5 failures)
- **TestNG XML parsing:** Reads `testng-results.xml` and counts passed and failed non-configuration test methods. Skipped methods are excluded from `total`, and `errors` remains `0`.
- **Parallel Aggregation**: Combines results from Chrome + Firefox executions
- **Branch-Specific Policies**:
  - **Threshold evaluation:** Evaluated in the Jenkinsfile `post { always }` block after `checkTestFailures()` returns counts. A threshold breach marks the build `UNSTABLE`.
  - **Branch-specific conversion:** `post { unstable }` calls `error(...)` only for production-candidate branches (`main`, `enhancements`), converting `UNSTABLE` to `FAILURE`; other test-running branches (`feature/*`, `bugfix/*`, `improvements`) remain `UNSTABLE`.

**Quality Gate Output Example:**

```
Quality Gate: 4/39 failures (threshold: 0)
Quality Gate: Build marked UNSTABLE due to 4 failures
```

Retry logic handles transient test failures during execution, while the quality gate evaluates final aggregated results to enforce build stability policies.

### AI Failure Analysis (Optional)

After the quality gate runs, the pipeline optionally invokes AI-assisted failure root cause analysis using `analyzeFailuresWithAi()` from the shared library. This feature:

- **Branch-Gated**: Only runs on branches configured in `getBranchConfig().aiAnalysisBranches`
- **Advisory Only**: Never blocks the build — runs after the quality gate decision
- **LLM-Powered**: Uses LangChain4j with a configurable LLM provider (Ollama/OpenAI)

When disabled for a branch, the pipeline logs: `AI Failure Analysis: Disabled for branch '<branch-name>'`

### Notifications

- **Email**: Sent for `UNSTABLE` and `FAILURE` builds only; no email is sent for `SUCCESS` builds. Production-candidate branches (`main`, `enhancements`) use `recipient-email-list` and are notified on every such build; other branches use `dev-recipient-email-list` and are notified only when the build result changes from the previous build (e.g., `SUCCESS` → `UNSTABLE`). Includes collected test failure summaries and a link to the Test Dashboard.
- **Qase (optional, disabled by default)**: When `ENABLE_QASE=false` or absent, no Qase API calls or credentials are used. When enabled on production-candidate branches (`main`, `enhancements`), the pipeline uses the documented Qase Results API and the explicit per-suite method-to-case mapping in `cicd/qase_config.json` (smoke: FB-1/FB-2; regression: FB-3/FB-4). The selected mapping and both expected browser `testng-results.xml` files are validated before any Qase run is created. Chrome and Firefox are reported in separate runs (two runs per enabled build, subject to the Qase free-plan quota), with one aggregated result per mapped test method. Reporting success is recorded only after read-back confirms both runs completed with the expected result statuses. Qase reporting failures are non-blocking and separately visible in the console and build description (`Qase Reporting: FAILED`) and in the structured archived `qase-reporting-status.json` artifact; Qase alone never marks the build `UNSTABLE` or `FAILURE`.

  **Qase status semantics:** Any `FAIL` invocation for a mapped method aggregates to `failed`; with no `FAIL` and at least one `PASS`, it aggregates to `passed` (including mixed `PASS`/`SKIP`); all `SKIP` aggregates to `skipped`. Configuration methods are excluded. A failed test outcome with accepted uploads is still a successful reporting result (the Qase run shows failed cases); reporting health is separate from test outcome. Qase acceptance/display of `skipped` results remains **unverified** pending controlled verification and is never converted to `passed`. No automatic retry, cleanup or rollback is performed.

### Cleanup

The `post { cleanup }` block runs regardless of the build result and attempts to shut down Selenium Grid containers. Resource cleanup is best-effort rather than guaranteed:

- **Grid containers:** The Compose project is stopped and its containers are removed through `docker-compose down`. Cleanup exceptions are logged; successful removal is not independently verified.
- **External Docker network:** The branch-scoped network (`selenium-grid-${BRANCH_NAME}`) remains after the current build. The next Grid startup attempts to remove it during pre-cleanup.
- **Jenkins workspace:** Workspace cleanup is not performed after the current build. `cleanWs()` executes at the beginning of the Unit Tests and Chrome/Firefox browser stages on configured pipeline branches.

## 4. Performance Optimizations

The pipeline includes several performance enhancements to balance speed and reliability:

### Pipeline Durability

**Conditional durability settings:**

- **Main branch:** `SURVIVABLE_NONATOMIC` - Balance of crash recovery and performance
- **All other branches (including `enhancements`, `feature/*`, `bugfix/*`, `improvements`):** `PERFORMANCE_OPTIMIZED` - Maximum speed, minimal metadata overhead

**Trade-off:** Feature builds cannot resume after crash but execute 20-30% faster. Acceptable since re-runs are cheap for CI tests.

### Build Retention

**Automatic cleanup:**

- Keeps last 5 builds per branch
- Retains artifacts for last 5 builds (reports, logs, AI analysis reports)
- HTML reports: `keepAll=false` (only latest retained)

**Result:** Build metadata stays under 1MB per build (down from 4-5MB), preventing UI slowdown.

### Other Optimizations

- **disableConcurrentBuilds**: Prevents resource conflicts with Selenium Grid
- **Jenkins controller JVM sizing:** The controller container is configured with an initial heap of 1 GB (`-Xms1g`), a maximum heap of 3 GB (`-Xmx3g`), G1GC (`-XX:+UseG1GC`), and a target maximum GC pause time of 200 ms (`-XX:MaxGCPauseMillis=200`).
- **Controller plugins:** The controller image installs the explicitly pinned plugins listed in `jenkins-controller-setup/plugins.txt`.

## 5. The Build Environment

### Docker Agent & Caching

The pipeline executes inside a custom Docker container (`flight-booking-agent-prewarmed:latest`) to ensure a consistent and clean build environment. This image contains all necessary tools (Java, Maven, Docker CLI) and a pre-warmed cache of all Maven dependencies.

Dependency caching is enforced by a custom `settings.xml` file with an `<updatePolicy>never</updatePolicy>`, which forces Maven to use the local cache and prevents any downloads during the build.

### When to Rebuild the Pre-warmed Image

The pipeline automatically detects when a rebuild is needed via `buildAgentImage()` from the shared library. It triggers a rebuild when any of these files change: `pom.xml`, `cicd/Dockerfile`, `cicd/Dockerfile-prewarmed`, or `cicd/settings.xml`. It also self-heals by rebuilding if the image is missing from the Docker host.

For manual rebuilds (e.g., during local development), rebuild after:

1. Adding, removing, or updating any dependencies in the `pom.xml`.
2. Changing system-level tools in the base Dockerfile.
3. Updating the base Maven/Java image version.

## 6. Local Development

### Running Tests Locally

```bash
# Run the default (smoke) test suite on default chrome browser
mvn clean test -Dselenium.grid.enabled=false

# Run the unit suite (23 tests; no browser or Grid required)
mvn clean test -P unit -DfailIfNoTests=true

# Run the known-limitations suite (expected to exit non-zero while the BlazeDemo limitation persists)
mvn clean test -P known-limitations -Dselenium.grid.enabled=false

# Run the regression suite by activating its profile
mvn clean test -P regression -Dselenium.grid.enabled=false

# Run a specific TestNG group (e.g., 'smoke')
mvn clean test -Dgroups=smoke -Dselenium.grid.enabled=false

# Run with a specific browser
mvn clean test -Dbrowser=firefox -Dselenium.grid.enabled=false
```

Activating `-P unit` or `-P known-limitations` deactivates the default-active `smoke` profile: Maven disables an `activeByDefault` profile when another profile in the same POM is activated.

Maven exits non-zero when tests fail, locally and in CI. `mvn test -P known-limitations` is expected to exit non-zero while the known application limitation persists.

## 7. Dependencies & Prerequisites

### Shared Library

The pipeline relies on a Jenkins Shared Library for reusable functions.

- **Name**: `jenkins-pipeline-library`

### Required Jenkins Credentials

The following credential IDs must be available in Jenkins for the pipeline to function correctly
(these are provisioned centrally via Jenkins Configuration as Code):

- `qase-api-token`: API token used only when optional Qase reporting is enabled (`ENABLE_QASE=true`) on production-candidate branches; the token is masked and never logged.
- `recipient-email-list`: Distribution list used for pipeline notifications on `main` and `enhancements`.
- `dev-recipient-email-list`: Distribution list used for pipeline notifications on branches other than `main` and `enhancements`.

## 8. Troubleshooting

### Common Issues

#### 1. Maven 'BUILD FAILURE' vs. Jenkins 'UNSTABLE' or 'FAILURE' Status

- **Symptom**: The Maven console output for a browser run shows `BUILD FAILURE`, but Jenkins reports `UNSTABLE` on feature branches or `FAILURE` on `main` and `enhancements`.
- **Explanation**: This is expected. `pom.xml` does not set `<testFailureIgnore>true</testFailureIgnore>`, so Maven exits non-zero when tests fail and local runs report failures through the exit code. In Jenkins, the browser Maven commands capture the exit code with `returnStatus: true` so report collection continues; the quality gate then reads the Surefire XML and decides `UNSTABLE` (feature branches) or `FAILURE` (protected branches) from the actual test results.
- **Action**: No action needed. Read the Surefire reports and quality gate output to see which tests failed; judge the build from the Jenkins result, not the Maven exit code.

#### 2. Unit Tests Stage Fails

- **Symptom**: The `Unit Tests` stage fails before `Initialize & Start Grid`, and no browser tests run.
- **Explanation**: The stage runs the `unit` profile and fails the build when Maven exits non-zero. Reports from `target/unit/surefire-reports/` are published before the stage fails. The known-limitations suite is not part of this stage.
- **Action**: Fix the failing unit test or compilation error and re-run. Locally, run `mvn clean test -P unit -DfailIfNoTests=true` and check the exit code or Surefire report.

#### 3. Dependency Resolution Issues

- **Symptom**: The build fails with a "dependency not found" error.
- **Explanation**: The `pom.xml` was likely updated with a new dependency, but the pre-warmed Docker image was not rebuilt. Note: The pipeline's `buildAgentImage()` stage should catch this automatically on the next run if `pom.xml` is in the changeset.
- **Solution**: If the automatic rebuild did not trigger (e.g., first build on a new agent), manually rebuild the `flight-booking-agent-prewarmed:latest` image and re-run the build.

#### 4. Test Failures on Protected Branches

- **Symptom**: The build is marked as `FAILURE` when tests fail on `main` or `enhancements`.
- **Explanation**: This is by design to enforce quality on protected branches.
- **Action**: Fix the failing tests in feature branch before merging.

#### 5. Docker/Network Errors

- **Symptom**: The build fails with a connection error or a Docker daemon error.
- **Explanation**: This can occur due to stale Docker networks or containers from previous runs. The pipeline enforces deterministic network lifecycle (teardown → create → connect) via `startDockerGrid()` to prevent this, but manual intervention may be needed if the cleanup stage was interrupted.
- **Action**: Run `docker network prune` and `docker container prune` on the build agent, then re-run the pipeline.

#### 6. Grid Connection Issues

- **Symptom**: Tests fail to connect to Selenium Grid.
- **Check**: Verify Grid containers are running using `docker ps`.
- **Action**: Check Docker logs (`docker-compose logs`) and restart the Grid if needed.

### Monitoring

- **Test Results**: View ExtentReports in build artifacts.
- **Build History**: Check Jenkins build history.
- **Logs**: Access detailed execution logs in Jenkins.

## 9. Best Practices

1. **Keep the Pre-warmed Image Up to Date**: The pipeline automates this via `buildAgentImage()`, but verify manually after major dependency overhauls.
2. **Run Tests Locally First**: Catch issues early before pushing code.
3. **Rebase Feature Branches Regularly**: Keep branches updated to avoid large merge conflicts.
4. **Monitor Test Flakiness**: Investigate and fix tests that fail intermittently.
5. **Use Meaningful Commit Messages**: Clearly explain the "what" and the "why" of changes.
6. **Document Significant Changes**: Update this guide when making major changes to the pipeline or framework.
