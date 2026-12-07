# Contributing to ForgeAI Pipeline Intelligence

Thank you for your interest in contributing! ForgeAI is an open-source Jenkins plugin and we welcome contributions of all kinds.

## How to Contribute

### Reporting Bugs

Open an issue using the **Bug Report** template. Include:
- Jenkins version and OS
- ForgeAI plugin version
- LLM provider and model used
- Steps to reproduce
- Expected vs actual behavior
- Relevant console log output

### Reporting Security Vulnerabilities

Do not open a public issue or pull request for a vulnerability. Report it through the
[Jenkins security process](https://www.jenkins.io/security/#reporting-vulnerabilities), so that it can be fixed
and announced in a coordinated way.

### Suggesting Features

Open an [issue](https://github.com/jenkinsci/forgeai-pipeline-intelligence-plugin/issues/new) and describe:
- The problem you're solving
- Your proposed solution
- Alternatives you've considered

### Submitting Code

1. Fork the repository and create a branch from `main`
2. Write your code following existing patterns
3. Add tests for what you change
4. Run `mvn clean verify` locally before pushing
5. Open a pull request against `main` with a clear description

Every pull request is built and tested on GitHub Actions (Java 17 and 21) and on ci.jenkins.io (Java 21, Linux
and Windows). ci.jenkins.io also publishes an incremental build of the pull request, which can be installed in a
Jenkins to try the change.

### Releases

Releases are automated; nobody tags or sets a version by hand. A maintainer labels each pull request, and the
label decides what happens when it is merged:

- `bug` or `enhancement`: a new version is released, usually within half an hour
- `documentation`, `dependencies` or no label: nothing is released; the change ships with the next release

See [Setting up automated plugin release](https://www.jenkins.io/doc/developer/publishing/releasing-cd/) for how
this works.

### Development Setup

```bash
# Prerequisites: JDK 17+, Maven 3.9+
git clone https://github.com/jenkinsci/forgeai-pipeline-intelligence-plugin.git
cd forgeai-pipeline-intelligence-plugin
mvn clean verify          # Build + test
mvn hpi:run               # Launch a local Jenkins with the plugin at http://localhost:8080/jenkins
```

[LOCAL_TESTING.md](LOCAL_TESTING.md) has the full guide. [`demo/`](demo) starts a Jenkins with the released
plugin and a local model in Docker.

### Code Style

- Java 17+ features are welcome (records, sealed classes, pattern matching)
- Follow existing package structure
- Javadoc on all public methods
- Use `@DataBoundSetter` / `@DataBoundConstructor` for Jenkins-persisted fields
- Tests use JUnit 5; tests that need a Jenkins use `@WithJenkins`. The build rejects JUnit 4 imports

### Security Rules for Code

- Web methods (`doCheck…`, `doFill…`, `doTestConnection`) are annotated `@POST` and check `Jenkins.ADMINISTER`
- Secrets come from Jenkins credentials. Never store one in a field, and never write one to a log or a report
- Everything a model returns is untrusted. Jelly views keep `escape-by-default='true'`, and anything written into
  HTML by hand is escaped
- What is analyzed is untrusted too: read only files inside the workspace, and pass nothing from the repository
  to a command line unchecked

### Adding a New Analyzer

1. Create a class extending `BaseAnalyzer` in `io.forgeai.jenkins.analyzers`
2. Implement `analyze()`, `analyzerName()`, `analyzerId()`, and send the prompt with `safeComplete()`
3. Register it in `ForgeAIStep.buildAnalyzerRegistry()` and in `ForgeAIScanStep`
4. Add a toggle in `ForgeAIGlobalConfiguration` and check it in `ForgeAIStep.isAnalyzerEnabled()`
5. Add the toggle to `config.jelly`
6. Add tests
7. Update `README.md` and `docs/index.adoc`

## Code of Conduct

Be kind, be respectful, be constructive. We follow the
[Jenkins Code of Conduct](https://www.jenkins.io/project/conduct/).

## License

By contributing, you agree that your contributions will be licensed under the MIT License.
