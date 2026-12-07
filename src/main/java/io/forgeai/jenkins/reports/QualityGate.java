package io.forgeai.jenkins.reports;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * What makes a build fail. Three conditions, each on or off:
 * <ul>
 *   <li>the composite score is below a threshold;</li>
 *   <li>a finding has a given severity or worse;</li>
 *   <li>one analyzer scores below a minimum.</li>
 * </ul>
 * The composite score is an average, so on its own it can hide one very bad result among good ones. The other
 * two conditions are there for that.
 *
 * <p>When any condition is on and an analyzer did not produce a usable result, the gate fails: a gate that
 * could not look at everything it was asked to must not pass.
 */
public final class QualityGate {

    /** Severities a finding gate can be set to, most severe first. */
    public static final List<String> SEVERITIES = List.of("CRITICAL", "HIGH", "MEDIUM", "LOW");

    private static final List<String> ALL_SEVERITIES = List.of("CRITICAL", "HIGH", "MEDIUM", "LOW", "INFO");

    private final boolean scoreGate;
    private final int threshold;
    private final String failOnSeverity;
    private final int minAnalyzerScore;

    /**
     * @param scoreGate        whether a composite score below {@code threshold} fails the build
     * @param threshold        minimum composite score, 1 to 10
     * @param failOnSeverity   CRITICAL, HIGH, MEDIUM or LOW to fail on a finding of that severity or worse;
     *                         {@code null} for off
     * @param minAnalyzerScore minimum score for every analyzer, 1 to 10; 0 for off
     */
    public QualityGate(boolean scoreGate, int threshold, String failOnSeverity, int minAnalyzerScore) {
        this.scoreGate = scoreGate;
        this.threshold = threshold;
        this.failOnSeverity = failOnSeverity;
        this.minAnalyzerScore = Math.max(0, Math.min(10, minAnalyzerScore));
    }

    /**
     * Reads a severity setting: {@code null} for blank, {@code none} or {@code off}; otherwise one of
     * {@link #SEVERITIES}, in any case.
     *
     * @throws IllegalArgumentException for anything else
     */
    public static String parseSeverity(String value) {
        String s = value == null ? "" : value.strip().toUpperCase(Locale.ROOT);
        if (s.isEmpty() || s.equals("NONE") || s.equals("OFF")) return null;
        if (!SEVERITIES.contains(s)) {
            throw new IllegalArgumentException("'" + value + "' is not one of none, "
                    + String.join(", ", SEVERITIES));
        }
        return s;
    }

    public boolean isScoreGate() { return scoreGate; }
    public int getThreshold() { return threshold; }
    public String getFailOnSeverity() { return failOnSeverity; }
    public int getMinAnalyzerScore() { return minAnalyzerScore; }

    /** True when at least one condition is on. */
    public boolean isEnabled() {
        return scoreGate || failOnSeverity != null || minAnalyzerScore > 0;
    }

    /**
     * Why the gate fails for these results, one entry per reason. Empty when it passes or is off. When
     * analyzers failed, that is the only reason given: the other conditions could not be evaluated fully.
     */
    public List<String> failures(List<AnalysisResult> results, Collection<String> failedAnalyzers) {
        List<String> reasons = new ArrayList<>();
        if (!isEnabled()) return reasons;
        if (!failedAnalyzers.isEmpty()) {
            reasons.add("analyzer(s) failed: " + String.join(", ", failedAnalyzers));
            return reasons;
        }
        if (results.isEmpty()) return reasons;

        if (scoreGate) {
            double composite = results.stream().mapToInt(AnalysisResult::getScore).average().orElse(0);
            if (composite < threshold) {
                reasons.add(String.format(Locale.ROOT, "composite score %.1f is below threshold %d",
                        composite, threshold));
            }
        }
        if (failOnSeverity != null) {
            int limit = ALL_SEVERITIES.indexOf(failOnSeverity);
            long count = results.stream().flatMap(r -> r.getFindings().stream())
                    .filter(f -> {
                        int rank = ALL_SEVERITIES.indexOf(
                                f.getSeverity() == null ? "" : f.getSeverity().toUpperCase(Locale.ROOT));
                        return rank >= 0 && rank <= limit;
                    })
                    .count();
            if (count > 0) {
                reasons.add(count + " finding(s) of severity " + severityText());
            }
        }
        if (minAnalyzerScore > 0) {
            for (AnalysisResult r : results) {
                if (r.getScore() < minAnalyzerScore) {
                    reasons.add(r.getAnalyzerId() + " scored " + r.getScore()
                            + ", below the per-analyzer minimum " + minAnalyzerScore);
                }
            }
        }
        return reasons;
    }

    /** The conditions that are on, for a "passed" message, e.g. {@code composite score at least 6, no finding of severity HIGH or worse}. */
    public String describe() {
        List<String> parts = new ArrayList<>();
        if (scoreGate) parts.add("composite score at least " + threshold);
        if (failOnSeverity != null) parts.add("no finding of severity " + severityText());
        if (minAnalyzerScore > 0) parts.add("every analyzer at least " + minAnalyzerScore);
        return String.join(", ", parts);
    }

    private String severityText() {
        return "CRITICAL".equals(failOnSeverity) ? failOnSeverity : failOnSeverity + " or worse";
    }
}
