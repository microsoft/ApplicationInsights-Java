// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.applicationinsights.agent.internal.preagg;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.incubator.ExtendedOpenTelemetry;
import io.opentelemetry.api.incubator.config.ConfigProvider;
import io.opentelemetry.api.logs.LoggerProvider;
import io.opentelemetry.api.metrics.MeterProvider;
import io.opentelemetry.api.trace.TracerProvider;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.metrics.InstrumentSelector;
import io.opentelemetry.sdk.metrics.SdkMeterProviderBuilder;
import io.opentelemetry.sdk.metrics.View;

public final class StandardMetricsOpenTelemetry implements ExtendedOpenTelemetry {
  private static volatile boolean enabled;

  private final OpenTelemetry delegate;
  private final MeterProvider meterProvider;

  private StandardMetricsOpenTelemetry(OpenTelemetry delegate) {
    this.delegate = delegate;
    meterProvider = wrap(delegate.getMeterProvider());
  }

  public static void enable(SdkMeterProviderBuilder builder) {
    for (MetricView view : MetricView.values()) {
      builder.registerView(
          InstrumentSelector.builder().setName(view.getInstrumentName()).build(),
          View.builder().setAttributeFilter(view.getAttributeNames()).build());
    }
    enabled = true;
  }

  // Called by the packaged agent's installer, before publishing the global API.
  public static OpenTelemetry decorate(OpenTelemetry delegate) {
    return enabled ? new StandardMetricsOpenTelemetry(delegate) : delegate;
  }

  public static MeterProvider wrap(MeterProvider delegate) {
    return name -> new StandardMetricsMeterBuilder(delegate.meterBuilder(name));
  }

  @Override
  public ConfigProvider getConfigProvider() {
    if (delegate instanceof ExtendedOpenTelemetry) {
      return ((ExtendedOpenTelemetry) delegate).getConfigProvider();
    }
    return ExtendedOpenTelemetry.super.getConfigProvider();
  }

  @Override
  public MeterProvider getMeterProvider() {
    return meterProvider;
  }

  @Override
  public TracerProvider getTracerProvider() {
    return delegate.getTracerProvider();
  }

  @Override
  public LoggerProvider getLogsBridge() {
    return delegate.getLogsBridge();
  }

  @Override
  public ContextPropagators getPropagators() {
    return delegate.getPropagators();
  }
}
