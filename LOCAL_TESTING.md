# Local Testing Guide — ForgeAI Pipeline Intelligence

This guide walks you through building ForgeAI and testing it on your own machine.

> **Only want to try the released plugin?** [`demo/`](demo) starts Jenkins, ForgeAI and a local model with one
> `docker compose up`. This guide is for testing a build of your own.

---

## Prerequisites

| Tool | Version | Install |
|------|---------|---------|
| JDK | 17+ | `sdk install java 17.0.10-tem` or [Adoptium](https://adoptium.net) |
| Maven | 3.9+ | `sdk install maven` or [Maven](https://maven.apache.org/download.cgi) |
| Git | 2.x | Pre-installed on most systems |
| Docker | 24+ | Optional, for containerized testing |

For **local LLM** testing (no API key needed):
| Tool | Install |
|------|---------|
| Ollama | `curl -fsSL https://ollama.ai/install.sh \| sh` |
| Recommended model | `ollama pull deepseek-coder:6.7b` (fast) or `ollama pull codellama:13b` |

---

## Step 1: Clone and Build

```bash
git clone https://github.com/jenkinsci/forgeai-pipeline-intelligence-plugin.git
cd forgeai-pipeline-intelligence-plugin

# Full build with tests
mvn clean verify

# Quick build (skip tests)
mvn clean package -DskipTests
```

The build produces `target/forgeai-pipeline-intelligence.hpi` — this is the installable plugin file.

---

## Step 2: Launch Local Jenkins with the Plugin

### Option A: Maven HPI Plugin (Recommended for Development)

```bash
# Launches Jenkins on http://localhost:8080/jenkins with the plugin pre-installed
mvn hpi:run

# Custom port:
mvn hpi:run -Dport=9090
```

Jenkins starts with an empty configuration. Navigate to **http://localhost:8080/jenkins**.

### Option B: Docker with Plugin Mounted

```bash
# Build the HPI first
mvn clean package -DskipTests

# Run Jenkins in Docker with the plugin
docker run -d \
  --name jenkins-forgeai-test \
  -p 8080:8080 \
  -v $(pwd)/target/forgeai-pipeline-intelligence.hpi:/var/jenkins_home/plugins/forgeai-pipeline-intelligence.hpi \
  jenkins/jenkins:lts-jdk21

# Get the initial admin password
docker exec jenkins-forgeai-test cat /var/jenkins_home/secrets/initialAdminPassword
```

In the setup wizard choose **Install suggested plugins**. ForgeAI provides Pipeline steps and depends on the
Credentials plugin and several API plugins; it does not load until they are installed. Then restart the container
(`docker restart jenkins-forgeai-test`) so that ForgeAI loads.

### Option C: Install into Existing Jenkins

1. Go to **Manage Jenkins → Plugins → Advanced Settings**
2. Under **Deploy Plugin**, upload `target/forgeai-pipeline-intelligence.hpi`
3. Restart Jenkins

---

## Step 3: Configure ForgeAI

1. Go to **Manage Jenkins → System** (or Configure System)
2. Scroll to **ForgeAI Pipeline Intelligence**
3. Configure your LLM provider:

### Using Ollama (Local — No API Key)

```
Provider:   Ollama (Local)
Endpoint:   http://localhost:11434
Model ID:   deepseek-coder:6.7b
API Key:    (leave empty)
```

Make sure Ollama is running: `ollama serve`. ForgeAI calls the LLM from the Jenkins controller, so the endpoint must be reachable from the controller (`localhost` is the controller's machine).

### Using OpenAI

```
Provider:   OpenAI / OpenAI-Compatible
Endpoint:   https://api.openai.com/
Model ID:   gpt-4o
API Key:    (create a Secret Text credential first)
```

To create the credential:
1. **Manage Jenkins → Credentials → System → Global credentials**
2. **Add Credentials → Secret text**
3. Paste your API key, give it an ID like `openai-api-key`
4. Select it in the ForgeAI dropdown

### Using Anthropic Claude

```
Provider:   Anthropic Claude
Endpoint:   https://api.anthropic.com/
Model ID:   claude-sonnet-5-5
API Key:    (create a Secret Text credential)
```

4. Click **Test Connection** to verify
5. Save

---

## Step 4: Create a Test Pipeline Job

1. **New Item → Pipeline**
2. Name it `forgeai-test`
3. In the Pipeline script, paste:

```groovy
pipeline {
    agent any
    stages {
        stage('Test ForgeAI') {
            steps {
                // Write a sample file to analyze
                writeFile file: 'Sample.java', text: '''
                    import java.util.*;
                    public class Sample {
                        private String password = "admin123"; // hardcoded!
                        public void processData(String input) {
                            String query = "SELECT * FROM users WHERE id = " + input; // SQL injection
                            System.out.println(query);
                        }
                        public void unused() { } // dead code
                    }
                '''

                script {
                    def report = forgeAI(
                        analyzers: ['code-review', 'vulnerability'],
                        sourceGlob: '**/*.java'
                    )
                    echo "Score: ${report.compositeScore}"
                    echo "Findings: ${report.totalFindings}"
                }
            }
            post {
                always {
                    archiveArtifacts artifacts: 'forgeai-reports/**', allowEmptyArchive: true
                }
            }
        }
    }
}
```

4. Click **Build Now**
5. Check the console output for ForgeAI analysis
6. Open **ForgeAI Analysis** on the build for the scores and findings

---

## Step 5: Validate the Report

After the build completes:

1. Open the **Console Output** — you should see:
   ```
   ╔══════════════════════════════════════════════════╗
   ║   🔥 ForgeAI Pipeline Intelligence              ║
   ║   Provider: Ollama Local (deepseek-coder:6.7b)  ║
   ╚══════════════════════════════════════════════════╝
   ```

2. The report should flag:
   - **Hardcoded password** (CRITICAL vulnerability)
   - **SQL injection** (CRITICAL vulnerability)
   - **Dead code** (LOW code-review finding)

3. The **ForgeAI Analysis** page of the build lists the same findings. The HTML report is in the build
   artifacts; download it to see it styled, because Jenkins blocks inline styles in archived files.

---

## Step 6: Run Unit Tests

```bash
# Run all tests
mvn test

# Run a specific test class
mvn test -Dtest=ForgeAIPluginTest
```

---

## Step 7: Integration Testing with Jenkins Test Harness

The Jenkins Test Harness starts a real Jenkins in memory. `ForgeAIStepTest`, `ProviderProxyTest` and
`ProviderHardeningTest` use it (`@WithJenkins`) to run the pipeline step, the build page and the providers
without calling a real LLM:

```bash
mvn test -Dtest=ForgeAIStepTest
```

---

## Step 8: Test with Different LLM Providers

Run the same pipeline with different backends to compare results:

| Provider | Model | Expected Behavior |
|----------|-------|-------------------|
| Ollama | `deepseek-coder:6.7b` | Fast, good for code review |
| Ollama | `codellama:13b` | Better accuracy, slower |
| OpenAI | `gpt-4o` | Best accuracy, requires API key |
| OpenAI | `gpt-4o-mini` | Good balance of speed/quality |
| Anthropic | `claude-sonnet-5-5` | Excellent code analysis |
| LM Studio | Any GGUF model | Local, use OpenAI-compatible endpoint |

---

## Troubleshooting

### "Connection test failed"
- Verify the endpoint URL (include trailing `/` for OpenAI)
- Check Ollama is running: `curl http://localhost:11434/api/tags`
- Verify API key credential is a **Secret text** type

### "LLM responded but JSON parsing failed"
- Some smaller models produce inconsistent JSON. Try a larger model.
- With an OpenAI-compatible server, turn on **Request JSON Responses** in the provider settings if the server
  supports `response_format: json_object`. Ollama is always asked for JSON.
- Check console output for the raw response.

### "file(s) did not fit in the analysis budget"
- One LLM request holds 60,000 characters of source, and an analyzer uses up to *Max Source Chunks per Analyzer*
  requests (default 4). Files beyond that are skipped, never cut. Narrow `sourceGlob`, use `scope: 'changes'`,
  or raise the setting.

### "file(s) are links that lead outside the workspace"
- ForgeAI does not read through a symbolic link that points out of the workspace. Copy the file into the
  workspace if it should be analyzed.

### "the endpoint redirects"
- ForgeAI does not follow redirects, because the request carries the API key. Set the endpoint to the URL
  the redirect points to.

### Build timeout
- Increase `timeoutSeconds` in global config (default: 120s)
- Local models (Ollama) may need 180-300s for large codebases

---

## Pre-Publishing Checklist

Before opening a pull request:

- [ ] `mvn clean verify` passes with zero test failures
- [ ] Tested with at least 2 different LLM providers
- [ ] The ForgeAI Analysis page and the HTML report show the results
- [ ] Global configuration saves and loads correctly after Jenkins restart
- [ ] Plugin works on Jenkins LTS (2.528.3+)
- [ ] `Test Connection` button works in admin UI
- [ ] Pipeline Snippet Generator shows ForgeAI steps correctly
- [ ] No hardcoded API keys or secrets in the codebase
- [ ] LICENSE file is present (MIT)
- [ ] README.md is comprehensive
- [ ] CONTRIBUTING.md is present
