# CI/CD Architecture – Selenium Automation Framework

## 1. Overview

This project uses a **Dockerized CI/CD setup with configuration-as-code** to execute Selenium + TestNG automation reliably across environments and browsers.

Key principles:

* **Configuration as code** (pipeline, Jenkins config, Docker)
* **Reproducible builds** using Docker
* **Optimized execution** via pre-warmed build agents
* **Parallel cross-browser execution** using Selenium Grid
* **Structured reporting & notifications**

## 2. Quick Start

```bash
# 1. Local Jenkins Setup (run from the jenkins-controller-setup repository)
#    Jenkins UI: http://localhost:8086/

For local development and validation, Jenkins is started using Docker Compose
with a JCasC-enabled configuration:

docker compose up -d

This starts a Jenkins controller configured using **Configuration as Code (JCasC)** for the
security realm, authorization, Jenkins URL, shared libraries, mailer/email-ext, credentials,
and Git tool. Plugins are preinstalled by the controller Dockerfile.

This local setup exists to:

* Validate full reproducibility
* Ensure consistent Jenkins behavior across environments
* Validate CI/CD behavior before pushing changes

# 2. Build agents (run from the framework repository root)
docker build -f cicd/Dockerfile -t flight-booking-agent:latest .
docker build -f cicd/Dockerfile-prewarmed -t flight-booking-agent-prewarmed:latest .


# 3. Push code and trigger pipeline
Pipeline handles Selenium Grid, parallel execution, reporting
```

## 3. High-Level Architecture

```
Developer Commit
      ↓
Git Repository (Multibranch)
      ↓
Jenkins (Dockerized, JCasC)
      ↓
Pre-warmed Docker Agent
      ↓
Selenium Grid (Docker Compose)
      ↓
Test Execution (Chrome / Firefox in parallel)
      ↓
Reports + Dashboards + Notifications
```

## 4. Jenkins Controller (Infrastructure as Code)

### Key Characteristics

* Runs as a **Docker container**
* Fully configured using **Jenkins Configuration as Code (JCasC)**
* Zero manual UI setup after container startup

### What is configured via JCasC

* Security realm (admin user)
* Authorization strategy
* Global shared libraries
* SMTP / Email extension
* Credentials (Qase token, email lists)
* Jenkins URL & global settings

**Benefits**

* Reproducible Jenkins setup
* Easy migration to another machine/environment
* No configuration drift

---

## 5. Jenkins Pipeline (Pipeline as Code)

### Style

* Declarative pipeline
* Uses a **custom shared library**
* No logic duplicated across Jenkinsfiles

### Pipeline Responsibilities

* Determine suite to run (smoke / regression)
* Conditionally rebuild agent image (if dependencies/Dockerfile changed)
* Apply branch-based execution rules
* **Unit Tests:** Runs the Maven unit-test suite (`-P unit`, currently 23 tests) before Selenium Grid startup on configured pipeline branches.
* Start and validate Selenium Grid
* **Approval Gate (Regression Only):** Requires manual approval before regression execution on production-candidate branches (`main`/`enhancements`) when `MANUAL_APPROVAL` is enabled; 30-minute timeout.
* Run tests in **parallel browsers**
* Collect, merge, and publish reports
* Notify stakeholders
* Attempt optional Qase reporting only when explicitly enabled (`ENABLE_QASE=true`) on production-candidate branches; reporting status is separate from build status

---

## 6. Jenkins Shared Library

Reusable pipeline logic is extracted into shared library functions:

**Versioning Strategy:**
- Production Jenkinsfile uses: `@Library('jenkins-pipeline-library@v1.4.5') _`
- Feature branches can test latest: `@Library('jenkins-pipeline-library@main') _`
- Shared library is versioned using semantic versioning (vMAJOR.MINOR.PATCH)
- Tags ensure deterministic builds and instant rollback capability

| Function                  | Responsibility                                  |
| ------------------------- | ----------------------------------------------- |
| `getBranchConfig()`       | Branch policies: active (`main`, `enhancements`), production candidates (`main`, `enhancements`), development (`enhancements`), experimental (`feature/*`, `bugfix/*`, `improvements`), AI analysis (`main`, `enhancements`); computes `pipelineBranches` |
| `determineTestSuite()`    | Decide smoke vs regression                      |
| `buildAgentImage()`       | Conditional Docker agent image rebuild (skip if unchanged, self-heal if missing) |
| `printBuildMetadata()`    | Log build metadata (suite, branch, trigger)     |
| `startDockerGrid()`       | Start + health-check Selenium Grid              |
| `stopDockerGrid()`        | Safe cleanup                                    |
| `checkTestFailures()`     | TestNG `testng-results.xml` parsing and pass/fail counting only; threshold enforcement is in the `Jenkinsfile` |
| `generateDashboard()`     | Consolidated HTML dashboard                     |
| `archiveAndPublishReports()` | Archive artifacts and publish HTML reports   |
| `sendBuildSummaryEmail()` | Email notifications                             |
| `updateQase()`            | Optional Qase Results API reporting for Chrome/Firefox (called only when enabled): validates mapping and browser XMLs, creates one run per browser, posts one aggregated result per mapped method, and verifies completion/results by read-back; non-blocking with separate status artifact |
| `analyzeFailuresWithAi()` | AI-powered failure root cause analysis (branch-gated, advisory-only) |

AI analysis is advisory and non-blocking — it runs after the quality gate and does not affect pipeline success or failure.

**Why Shared Library**

* Enforces standards
* Reduces Jenkinsfile complexity
* Scales to multiple projects

---

## 7. Pre-Warmed Build Agents

### Purpose

Reduce build startup time and dependency-resolution overhead by preloading Maven dependencies and plugins into the pre-warmed agent image.

### Strategy

Two layered Docker images:

1. **Base agent**

   * Java 21
   * Maven
   * Docker CLI
   * Docker Compose
2. **Pre-warmed agent**

   * Project source code
   * All Maven dependencies pre-downloaded
   * Uses custom `settings.xml`

### Maven Caching Strategy

* `force-local-cache` Maven profile
* `updatePolicy=never`
* Snapshot downloads disabled

**Outcome**

* Deterministic builds
* Faster pipelines
* No surprise dependency changes

---

## 8. Selenium Grid Orchestration

### Execution Model

* Selenium Grid runs via Docker Compose
* Separate containers:

  * `selenium-hub`
  * `chrome` node
  * `firefox` node

### Design Highlights

* Docker Grid resource isolation: The Grid network is named using the branch name (`selenium-grid-${BRANCH_NAME}`), while the Docker Compose project is derived from the Jenkins job name. `disableConcurrentBuilds()` prevents overlapping executions of the same Jenkins job. Grid startup performs best-effort pre-cleanup before creating the network and starting the containers. Network naming is branch-scoped rather than unique per pipeline run.
* Controlled max sessions per browser
* `/dev/shm` mounting to prevent browser crashes
* Health checks before test execution

**Result**

* Reliable parallel execution
* Easy horizontal scaling (add nodes)

---

## 9. Test Execution Flow

1. Conditional agent image rebuild (skipped if no dependency/Dockerfile changes detected)
2. Jenkins spins up pre-warmed agent
3. **Unit Tests:** Runs the Maven unit-test suite (`-P unit`, currently 23 tests) before Selenium Grid startup on configured pipeline branches.
4. Selenium Grid is started and validated
5. **Approval Gate (Regression Only):** Requires manual approval before regression execution on production-candidate branches (`main`/`enhancements`) when `MANUAL_APPROVAL` is enabled; 30-minute timeout.
6. Tests execute in parallel:

   * Chrome
   * Firefox

   Parallelism is at the Jenkins pipeline stage level — each browser runs in its own Docker container simultaneously.

7. Each browser:

   * Uses its own workspace (`main` and `main@2`)
   * Generates isolated reports and surefire XMLs
   * Surefire reports are isolated per browser via POM binding (-Dsurefire.reportsDirectory=target/{browser}/surefire-reports),
     with an OS-level bash mv step providing an additional safety net should report routing differ across environments.
   * Logs are renamed per browser (`chrome-automation.log`, `firefox-automation.log`) before stashing
8. Results are stashed, unstashed, and aggregated:
   * Surefire XMLs exist at distinct paths — no overwrite collision
   * Per-browser logs are concatenated into a single `automation.log` for AI analysis context

---

## 10. Reporting & Dashboards

### Reporting Mechanisms

* **ExtentReports** (per browser)
* Consolidated **HTML dashboard**
* Jenkins archived artifacts

### Failure Aggregation

* Failures collected across threads
* **Each browser execution writes its own failure summary file**
* **Dashboard and email aggregate the browser-specific summaries**
* Used for dashboards and email alerts

---

## 11. Notifications & Test Management

### Email Notifications

* HTML summary
* Links to reports
* Failure/unstable email notifications with branch-dependent recipients:
  * Production-candidate branches (`main`, `enhancements`) use `recipient-email-list` and are notified on every `UNSTABLE` or `FAILURE` build.
  * Other branches (`feature/*`, `bugfix/*`, `improvements`) use `dev-recipient-email-list` and are notified only when the result changes from the previous build.
* No email is sent for `SUCCESS` builds (a `SUCCESS` template exists in `sendBuildSummaryEmail()`, but the pipeline invokes it only on `UNSTABLE`/`FAILURE`).

### Qase Reporting (Optional)

* Disabled by default (`ENABLE_QASE=false`); when disabled or absent, no Qase API calls or credentials are used. When enabled, reporting is limited to production-candidate branches (`main`, `enhancements`) and uses the existing `qase-api-token` credential through a masked binding.
* Uses the documented Qase Results API with explicit per-suite method-to-case mapping in `cicd/qase_config.json` (smoke: FB-1/FB-2; regression: FB-3/FB-4). No `@QaseId` annotations or legacy TestNG XML upload endpoint are used.
* Pre-validates the selected mapping and both expected browser `testng-results.xml` files before creating any Qase run. Chrome and Firefox are reported in separate Qase runs (two runs per enabled build, subject to the free-plan quota), with one aggregated result per mapped test method (any `FAIL` → `failed`; no `FAIL` with at least one `PASS` → `passed`; all `SKIP` → `skipped`; configuration methods excluded).
* Reporting health is separate from build status. Qase reporting failures never mark the build `UNSTABLE` or `FAILURE`; the console and build description show `Qase Reporting: SUCCESS` or `Qase Reporting: FAILED`, and the archived `qase-reporting-status.json` artifact records the structured per-browser status. Reporting success requires read-back confirmation that both runs completed with the expected result statuses.
* Qase acceptance/display of `skipped` results remains **unverified** pending controlled verification and is never converted to `passed`. No automatic retry, cleanup or rollback is performed.

---

## 12. Environment Strategy

| Aspect          | Strategy                      |
| --------------- | ----------------------------- |
| Configuration   | Environment variables         |
| Secrets         | Externalized (not in repo)    |
| Environments    | QA / Staging / Production     |
| Branch behavior | Controlled via shared library |
| Dependency updates | Dependabot (patch-only, weekly) — bot branches are implicitly excluded from pipeline via branch allowlist |

---

## 13. Design Principles & Benefits

* **Scalable:** Parallel browsers with isolated containers and networks
* **Reliable:** Thread-safe execution with deterministic dependency resolution
* **Maintainable:** Shared libraries and clear separation between pipeline orchestration and logic
* **Production-grade:** Configuration-driven and modular CI/CD design
* **Extensible:** Architecture supports evolution toward cloud-hosted agents or container orchestration without rewriting pipeline logic

---

## 14. Quality Gates

### Purpose

Automated validation of test results. Threshold breaches mark the build `UNSTABLE`; on production-candidate branches (`main`, `enhancements`) the build is converted to `FAILURE`.

### Implementation

* **Threshold-based enforcement:** Evaluated in the Jenkinsfile `post { always }` block after `checkTestFailures()` returns counts; `QUALITY_GATE_THRESHOLD` choices are `0`, `1`, `2`, and `5` (default `0`). A build is marked `UNSTABLE` when failures exceed the threshold.
* **TestNG XML parsing:** Reads `testng-results.xml` and counts passed and failed non-configuration test methods.
* **Result counts:** Returns `total`, `failures`, and `errors`; skipped methods are excluded from `total`, and `errors` remains `0`.
* **Parallel result aggregation**: Combines Chrome + Firefox test results from isolated surefire directories
* **Defense-in-depth isolation**: POM binding ensures Maven writes to `target/{browser}/surefire-reports/`; bash `mv` commands guarantee isolation regardless of Maven's CLI property resolution behavior
* **Branch-specific conversion:** `post { unstable }` calls `error(...)` only for `productionCandidateBranches` (`main`, `enhancements`), converting `UNSTABLE` to `FAILURE`; other test-running branches (`feature/*`, `bugfix/*`, `improvements`) remain `UNSTABLE`.
* **No tests found:** `FAIL_ON_NO_TESTS` (default `true`) marks the build `UNSTABLE` when zero tests are parsed.

### Key Features

* Type-safe parameter conversion
* Handles "no tests found" scenarios
* Clear console logging with emojis for visibility
* Email notifications on `UNSTABLE`/`FAILURE` builds - production-candidate branches always; other branches on result change.

---

## 15. Future Evolution (Roadmap)

* Kubernetes-based Selenium Grid for large-scale parallel execution
* Jenkins agent autoscaling to optimize CI resource usage
* Quality gate enhancements (severity-aware thresholds, failure trend analysis)

