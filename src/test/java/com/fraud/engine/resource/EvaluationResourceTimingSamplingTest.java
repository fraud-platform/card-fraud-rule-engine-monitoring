package com.fraud.engine.resource;

import com.fraud.engine.config.EvaluationConfig;
import com.fraud.engine.domain.Decision;
import com.fraud.engine.domain.Rule;
import com.fraud.engine.domain.Ruleset;
import com.fraud.engine.domain.TimingBreakdown;
import com.fraud.engine.domain.TransactionContext;
import com.fraud.engine.engine.MonitoringEvaluator;
import com.fraud.engine.engine.RuleEvaluator;
import com.fraud.engine.kafka.DecisionPublisher;
import com.fraud.engine.ruleset.RulesetRegistry;
import com.fraud.engine.util.EngineMetrics;
import com.fraud.engine.util.RulesetKeyResolver;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.lang.reflect.Field;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Covers the ported Task 4 reviewer fix: {@code EvaluationResource}'s own detailed-timing sample
 * decision must fold in the non-probabilistic "debug enabled" flag, not just the config sample
 * rate. Otherwise, when {@code app.evaluation.debug.enabled=true} forces RuleEvaluator to create
 * a non-null {@code TimingBreakdown} (regardless of the sample roll), the resource would still
 * have skipped its own lookup/rule-evaluation instrumentation, leaving those fields unset on an
 * otherwise-present breakdown.
 * <p>
 * This is a plain unit test (no CDI container) that drives the real
 * {@code EvaluationResource.evaluateMonitoring(...)} code path directly, with the heavy Kafka
 * dependency ({@code DecisionPublisher}) mocked out via Mockito. Unlike AUTH, the MONITORING
 * response body IS the full {@link Decision} (including {@code TimingBreakdown} when present),
 * so the response entity itself is asserted directly rather than needing to inspect an
 * out-of-band captured argument.
 */
class EvaluationResourceTimingSamplingTest {

    /**
     * {@code RuleEvaluator}'s CDI-injected fields are package-private in {@code
     * com.fraud.engine.engine} (by design, so same-package unit tests can wire them directly -
     * see {@code RuleEvaluatorTimingSamplingTest}). This test lives in {@code
     * com.fraud.engine.resource} to exercise the real {@code EvaluationResource} code path, so it
     * reaches across the package boundary via reflection rather than widening production field
     * visibility just for a test.
     */
    private static void setField(Object target, String fieldName, Object value) {
        try {
            Field field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException("Failed to set test field " + fieldName, e);
        }
    }

    private EvaluationResource newResource(EvaluationConfig sharedConfig, Ruleset ruleset,
                                            DecisionPublisher decisionPublisher) {
        EvaluationResource resource = new EvaluationResource();

        MonitoringEvaluator monitoringEvaluator = new MonitoringEvaluator();
        setField(monitoringEvaluator, "evaluationConfig", new EvaluationConfig());

        RuleEvaluator ruleEvaluator = new RuleEvaluator();
        setField(ruleEvaluator, "monitoringEvaluator", monitoringEvaluator);
        setField(ruleEvaluator, "evaluationConfig", sharedConfig);
        setField(ruleEvaluator, "engineMetrics", new EngineMetrics());

        RulesetRegistry rulesetRegistry = new RulesetRegistry();
        rulesetRegistry.register(ruleset);

        resource.ruleEvaluator = ruleEvaluator;
        resource.rulesetRegistry = rulesetRegistry;
        resource.rulesetKeyResolver = new RulesetKeyResolver();
        resource.engineMetrics = new EngineMetrics();
        resource.evaluationConfig = sharedConfig;
        resource.decisionPublisher = decisionPublisher;
        return resource;
    }

    private Ruleset newMonitoringRuleset() {
        Ruleset ruleset = new Ruleset("CARD_MONITORING", 1);
        ruleset.setEvaluationType("MONITORING");
        Rule rule = new Rule("r1", "always-decline", "DECLINE");
        rule.setPriority(100);
        ruleset.addRule(rule);
        return ruleset;
    }

    private TransactionContext newTransaction() {
        TransactionContext txn = new TransactionContext();
        txn.setTransactionId("txn-resource-1");
        txn.setDecision("APPROVE");
        return txn;
    }

    @Test
    void sampleRateZero_debugEnabled_stillRecordsFullTimingIncludingLookup() {
        EvaluationConfig config = new EvaluationConfig();
        config.timingSampleEveryN = 0;   // sampling roll alone would skip
        config.debugEnabled = true;      // but debug mode is globally on
        config.debugSampleRate = 0;      // and the per-request debug-capture roll always says "no"

        DecisionPublisher decisionPublisher = Mockito.mock(DecisionPublisher.class);
        EvaluationResource resource = newResource(config, newMonitoringRuleset(), decisionPublisher);

        Response response = resource.evaluateMonitoring(newTransaction());
        assertThat(response.getStatus()).isEqualTo(200);

        Decision decision = (Decision) response.getEntity();
        TimingBreakdown breakdown = decision.getTimingBreakdown();
        assertThat(breakdown).isNotNull();
        assertThat(breakdown.getRulesetLookupTimeMs()).isNotNull();
        assertThat(breakdown.getRuleEvaluationTimeMs()).isNotNull();

        ArgumentCaptor<Decision> captor = ArgumentCaptor.forClass(Decision.class);
        Mockito.verify(decisionPublisher).publishDecisionAsync(captor.capture());
        assertThat(captor.getValue().getTimingBreakdown()).isNotNull();
    }

    @Test
    void sampleRateZero_debugDisabled_leavesTimingBreakdownNull() {
        EvaluationConfig config = new EvaluationConfig();
        config.timingSampleEveryN = 0;
        config.debugEnabled = false;

        DecisionPublisher decisionPublisher = Mockito.mock(DecisionPublisher.class);
        EvaluationResource resource = newResource(config, newMonitoringRuleset(), decisionPublisher);

        Response response = resource.evaluateMonitoring(newTransaction());
        assertThat(response.getStatus()).isEqualTo(200);

        Decision decision = (Decision) response.getEntity();
        assertThat(decision.getTimingBreakdown()).isNull();

        ArgumentCaptor<Decision> captor = ArgumentCaptor.forClass(Decision.class);
        Mockito.verify(decisionPublisher).publishDecisionAsync(captor.capture());
        assertThat(captor.getValue().getTimingBreakdown()).isNull();
    }

    @Test
    void sampleRateOne_alwaysRecordsFullTimingRegardlessOfDebugFlag() {
        EvaluationConfig config = new EvaluationConfig();
        config.timingSampleEveryN = 1;
        config.debugEnabled = false;

        DecisionPublisher decisionPublisher = Mockito.mock(DecisionPublisher.class);
        EvaluationResource resource = newResource(config, newMonitoringRuleset(), decisionPublisher);

        Response response = resource.evaluateMonitoring(newTransaction());
        assertThat(response.getStatus()).isEqualTo(200);

        Decision decision = (Decision) response.getEntity();
        TimingBreakdown breakdown = decision.getTimingBreakdown();
        assertThat(breakdown).isNotNull();
        assertThat(breakdown.getRulesetLookupTimeMs()).isNotNull();
        assertThat(breakdown.getRuleEvaluationTimeMs()).isNotNull();
    }
}
