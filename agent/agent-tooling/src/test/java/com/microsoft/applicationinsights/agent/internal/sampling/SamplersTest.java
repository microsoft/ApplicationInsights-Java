// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.applicationinsights.agent.internal.sampling;

import static io.opentelemetry.sdk.trace.samplers.SamplingDecision.DROP;
import static io.opentelemetry.sdk.trace.samplers.SamplingDecision.RECORD_AND_SAMPLE;
import static org.assertj.core.api.Assertions.assertThat;

import com.azure.monitor.opentelemetry.autoconfigure.implementation.AiSemanticAttributes;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.applicationinsights.agent.internal.configuration.Configuration;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import io.opentelemetry.sdk.trace.samplers.SamplingDecision;
import java.io.IOException;
import java.util.Collections;
import org.junit.jupiter.api.Test;

class SamplersTest {

  private static final String KEEP_INPROC =
      "{\"telemetryType\":\"dependency/inproc\",\"percentage\":100}";
  private static final String DROP_DEPENDENCIES =
      "{\"telemetryType\":\"dependency\",\"percentage\":0}";

  @Test
  void keepOnlyInProcDependencies() throws IOException {
    Sampler sampler = sampler(100, KEEP_INPROC, DROP_DEPENDENCIES);

    assertThat(sample(sampler, SpanKind.INTERNAL, Attributes.empty())).isEqualTo(RECORD_AND_SAMPLE);
    assertThat(sample(sampler, SpanKind.CLIENT, Attributes.empty())).isEqualTo(DROP);
    assertThat(sample(sampler, SpanKind.PRODUCER, Attributes.empty())).isEqualTo(DROP);
  }

  @Test
  void earlierDependencyOverrideStillWins() throws IOException {
    Sampler sampler = sampler(100, DROP_DEPENDENCIES, KEEP_INPROC);

    assertThat(sample(sampler, SpanKind.INTERNAL, Attributes.empty())).isEqualTo(DROP);
  }

  @Test
  void inProcOverrideRespectsAttributesAndFallsBackToDefault() throws IOException {
    Sampler sampler =
        sampler(
            0,
            "{\"telemetryType\":\"dependency/inproc\",\"percentage\":100,"
                + "\"attributes\":[{\"key\":\"custom.key\"}]}");
    Attributes attributes = Attributes.of(AttributeKey.stringKey("custom.key"), "value");

    assertThat(sample(sampler, SpanKind.INTERNAL, attributes)).isEqualTo(RECORD_AND_SAMPLE);
    assertThat(sample(sampler, SpanKind.INTERNAL, Attributes.empty())).isEqualTo(DROP);
    assertThat(sample(sampler, SpanKind.CLIENT, attributes)).isEqualTo(DROP);
  }

  @Test
  void parentlessScheduledJobsRemainRequests() throws IOException {
    Sampler sampler = sampler(0, KEEP_INPROC);
    Attributes job = Attributes.of(AiSemanticAttributes.JOB_SYSTEM, "quartz");

    assertThat(sample(sampler, SpanKind.INTERNAL, job)).isEqualTo(DROP);
    assertThat(sample(sampler, SpanKind.SERVER, Attributes.empty())).isEqualTo(DROP);
  }

  @Test
  void inProcOverrideCanDropInternalSpansWithoutDroppingClients() throws IOException {
    Sampler sampler = sampler(100, "{\"telemetryType\":\"dependency/inproc\",\"percentage\":0}");

    assertThat(sample(sampler, SpanKind.INTERNAL, Attributes.empty())).isEqualTo(DROP);
    assertThat(sample(sampler, SpanKind.CLIENT, Attributes.empty())).isEqualTo(RECORD_AND_SAMPLE);
  }

  private static Sampler sampler(int percentage, String... overrides) throws IOException {
    String json =
        "{\"percentage\":" + percentage + ",\"overrides\":[" + String.join(",", overrides) + "]}";
    Configuration.Sampling sampling =
        new ObjectMapper().readValue(json, Configuration.Sampling.class);
    return Samplers.getSampler(sampling, new Configuration.SamplingPreview());
  }

  private static SamplingDecision sample(Sampler sampler, SpanKind kind, Attributes attributes) {
    return sampler
        .shouldSample(
            Context.root(),
            "27272727272727272727272727272727",
            "test",
            kind,
            attributes,
            Collections.emptyList())
        .getDecision();
  }
}
