// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.applicationinsights.agent.internal.profiler.triggers;

import com.microsoft.applicationinsights.agent.internal.configuration.Configuration;
import com.microsoft.applicationinsights.agent.internal.profiler.testutil.TestTimeSource;
import com.microsoft.applicationinsights.alerting.AlertingSubsystem;
import com.microsoft.applicationinsights.alerting.alert.AlertBreach;
import com.microsoft.applicationinsights.alerting.analysis.TimeSource;
import com.microsoft.applicationinsights.alerting.analysis.pipelines.AlertPipelineMultiplexer;
import com.microsoft.applicationinsights.alerting.config.AlertMetricType;
import com.microsoft.applicationinsights.alerting.config.AlertingProfileFileTriggerConfiguration;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

public class AlertTriggerSpanProcessorTest {

  interface Handle {
    void accept(
        AlertTriggerSpanProcessor spanExporter,
        AtomicBoolean alertCalled,
        TestTimeSource timeSource)
        throws InterruptedException;
  }

  @Test
  public void matchingFilterCausesAlert() throws InterruptedException {
    run((spanExporter, alertCalled, timeSource) -> {
      for (int i = 0; i < 10; i++) {
        spanExporter.onEnd(buildSampleSpan("fooBar", 20000));
        timeSource.increment(10000);
      }

      Assertions.assertTrue(alertCalled.get());
    });
  }

  @Test
  public void underThresholdDataDoesNotCauseAlert() throws InterruptedException {
    run((spanExporter, alertCalled, timeSource) -> {
      for (int i = 0; i < 100000; i += 10) {
        timeSource.setNow(Instant.EPOCH.plus(i, ChronoUnit.MILLIS));
        spanExporter.onEnd(buildSampleSpan("fooBar", 2000));
      }

      Assertions.assertFalse(alertCalled.get());
    });
  }

  @Test
  public void underThenOverThresholdDataDoesCauseAlert() throws InterruptedException {
    run((spanExporter, alertCalled, timeSource) -> {
      for (int i = 0; i < 100000; i += 10) {
        timeSource.setNow(Instant.EPOCH.plus(i, ChronoUnit.MILLIS));
        spanExporter.onEnd(buildSampleSpan("fooBar", 2000));
      }

      Assertions.assertFalse(alertCalled.get());

      for (int i = 100000; i < 200000; i += 10) {
        timeSource.setNow(Instant.EPOCH.plus(i, ChronoUnit.MILLIS));
        spanExporter.onEnd(buildSampleSpan("fooBar", 200000));
      }

      Thread.sleep(100);

      Assertions.assertTrue(alertCalled.get());
    });
  }

  private static ReadableSpan buildSampleSpan(String fooBar, int durationMillis) {
    Instant end = Instant.now();
    Instant start = end.minusMillis(durationMillis);
    Span span =
        // since OpenTelemetry SDK 1.67.0, a tracer provider without span processors returns a
        // no-op tracer
        SdkTracerProvider.builder()
            .addSpanProcessor(SimpleSpanProcessor.create(SpanExporter.composite()))
            .build()
            .get("test")
            .spanBuilder(fooBar)
            .setStartTimestamp(start)
            .setSpanKind(SpanKind.SERVER)
            .startSpan();
    span.setStatus(StatusCode.OK).end(end);
    return (ReadableSpan) span;
  }

  @Test
  public void nonMatchingFilterDoesNotCauseAlert() throws InterruptedException {
    run((spanExporter, alertCalled, timeSource) -> {
      for (int i = 0; i < 10; i++) {
        spanExporter.onEnd(buildSampleSpan("does-not-match", 20000));
        timeSource.increment(10000);
      }

      Assertions.assertFalse(alertCalled.get());
    });
  }

  private static void run(Handle handle) throws InterruptedException {
    AtomicBoolean called = new AtomicBoolean(false);
    Consumer<AlertBreach> alertAction =
        alertBreach -> {
          called.set(true);
        };

    Configuration.RequestTrigger triggerConfig = new Configuration.RequestTrigger();
    triggerConfig.filter.type = Configuration.RequestFilterType.NAME_REGEX;
    triggerConfig.filter.value = "foo.*";
    triggerConfig.threshold.value = 0.75f;

    AlertingSubsystem alertingSubsystem =
        AlertingSubsystem.create(
            alertAction,
            TimeSource.DEFAULT,
            AlertingProfileFileTriggerConfiguration.createDefault());

    TestTimeSource timeSource = new TestTimeSource();
    timeSource.setNow(Instant.EPOCH);

    alertingSubsystem.setPipeline(
        AlertMetricType.REQUEST,
        new AlertPipelineMultiplexer(
            Collections.singletonList(
                RequestAlertPipelineBuilder.build(triggerConfig, alertAction, timeSource))));

    AlertTriggerSpanProcessor spanExporter = new AlertTriggerSpanProcessor(() -> alertingSubsystem);

    handle.accept(spanExporter, called, timeSource);
  }
}
