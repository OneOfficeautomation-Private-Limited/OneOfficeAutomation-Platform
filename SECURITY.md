# Security policy

## Reporting a vulnerability

Email **support@oneofficeautomation.com** with "Security" in the subject. Please include the version (the setup or MSI file name), what you did, what happened, and how to reproduce it. Do not include real customer
data or passwords.

We confirm that we received your report, keep you informed while we investigate, and tell you when a fix is released.
Please give us time to release a fix before you publish details.

## Supported versions

The latest release receives security fixes. Customers on an older release are asked to upgrade.

## Security scans

Every push to master, every pull request and a weekly run scan the code: CodeQL, a secret scan (TruffleHog), a
dependency review of pull requests, and Dependabot's weekly update pull requests. What runs, what fails and where the
results are: [docs/infrastructure/08-security-hardening.md, section 15](docs/infrastructure/08-security-hardening.md#15-security-scans-of-the-code).

## For security reviewers

[docs/architecture/06-security-architecture.md#14-independent-security-review](docs/architecture/06-security-architecture.md#14-independent-security-review) describes the scope, how to set up a test installation, the
controls in place and the known gaps.
