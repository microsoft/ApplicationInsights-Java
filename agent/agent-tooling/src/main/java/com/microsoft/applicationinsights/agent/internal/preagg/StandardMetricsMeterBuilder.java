// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.applicationinsights.agent.internal.preagg;

import com.azure.monitor.opentelemetry.autoconfigure.implementation.AiSemanticAttributes;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.incubator.metrics.BoundDoubleHistogram;
import io.opentelemetry.api.incubator.metrics.BoundLongHistogram;
import io.opentelemetry.api.incubator.metrics.ExtendedDoubleHistogram;
import io.opentelemetry.api.incubator.metrics.ExtendedDoubleHistogramBuilder;
import io.opentelemetry.api.incubator.metrics.ExtendedLongHistogram;
import io.opentelemetry.api.incubator.metrics.ExtendedLongHistogramBuilder;
import io.opentelemetry.api.metrics.BatchCallback;
import io.opentelemetry.api.metrics.DoubleGaugeBuilder;
import io.opentelemetry.api.metrics.DoubleHistogram;
import io.opentelemetry.api.metrics.DoubleHistogramBuilder;
import io.opentelemetry.api.metrics.LongCounterBuilder;
import io.opentelemetry.api.metrics.LongHistogram;
import io.opentelemetry.api.metrics.LongHistogramBuilder;
import io.opentelemetry.api.metrics.LongUpDownCounterBuilder;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.api.metrics.MeterBuilder;
import io.opentelemetry.api.metrics.ObservableMeasurement;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;
import java.util.List;

final class StandardMetricsMeterBuilder implements MeterBuilder {
  private final MeterBuilder delegate;

  StandardMetricsMeterBuilder(MeterBuilder delegate) {
    this.delegate = delegate;
  }

  @Override
  public MeterBuilder setInstrumentationVersion(String version) {
    delegate.setInstrumentationVersion(version);
    return this;
  }

  @Override
  public MeterBuilder setSchemaUrl(String schemaUrl) {
    delegate.setSchemaUrl(schemaUrl);
    return this;
  }

  @Override
  public Meter build() {
    return new StandardMetricsMeter(delegate.build());
  }

  private static final class StandardMetricsMeter implements Meter {
    private final Meter delegate;

    private StandardMetricsMeter(Meter delegate) {
      this.delegate = delegate;
    }

    @Override
    public LongCounterBuilder counterBuilder(String name) {
      return delegate.counterBuilder(name);
    }

    @Override
    public LongUpDownCounterBuilder upDownCounterBuilder(String name) {
      return delegate.upDownCounterBuilder(name);
    }

    @Override
    public DoubleHistogramBuilder histogramBuilder(String name) {
      DoubleHistogramBuilder builder = delegate.histogramBuilder(name);
      MetricView view = MetricView.forName(name);
      return view == null ? builder : new DoubleBuilder(builder, view);
    }

    @Override
    public DoubleGaugeBuilder gaugeBuilder(String name) {
      return delegate.gaugeBuilder(name);
    }

    @Override
    public BatchCallback batchCallback(
        Runnable callback, ObservableMeasurement measurement, ObservableMeasurement... additional) {
      return delegate.batchCallback(callback, measurement, additional);
    }
  }

  private static final class DoubleBuilder implements ExtendedDoubleHistogramBuilder {
    private final DoubleHistogramBuilder delegate;
    private final MetricView view;

    private DoubleBuilder(DoubleHistogramBuilder delegate, MetricView view) {
      this.delegate = delegate;
      this.view = view;
    }

    @Override
    public DoubleHistogramBuilder setDescription(String description) {
      delegate.setDescription(description);
      return this;
    }

    @Override
    public DoubleHistogramBuilder setUnit(String unit) {
      delegate.setUnit(unit);
      return this;
    }

    @Override
    public DoubleHistogramBuilder setExplicitBucketBoundariesAdvice(List<Double> boundaries) {
      delegate.setExplicitBucketBoundariesAdvice(boundaries);
      return this;
    }

    @Override
    public ExtendedDoubleHistogramBuilder setAttributesAdvice(List<AttributeKey<?>> attributes) {
      if (delegate instanceof ExtendedDoubleHistogramBuilder) {
        ((ExtendedDoubleHistogramBuilder) delegate).setAttributesAdvice(attributes);
      }
      return this;
    }

    @Override
    public LongHistogramBuilder ofLongs() {
      return new LongBuilder(delegate.ofLongs(), view);
    }

    @Override
    public DoubleHistogram build() {
      return new StandardDoubleHistogram(delegate.build(), view);
    }
  }

  private static final class LongBuilder implements ExtendedLongHistogramBuilder {
    private final LongHistogramBuilder delegate;
    private final MetricView view;

    private LongBuilder(LongHistogramBuilder delegate, MetricView view) {
      this.delegate = delegate;
      this.view = view;
    }

    @Override
    public LongHistogramBuilder setDescription(String description) {
      delegate.setDescription(description);
      return this;
    }

    @Override
    public LongHistogramBuilder setUnit(String unit) {
      delegate.setUnit(unit);
      return this;
    }

    @Override
    public LongHistogramBuilder setExplicitBucketBoundariesAdvice(List<Long> boundaries) {
      delegate.setExplicitBucketBoundariesAdvice(boundaries);
      return this;
    }

    @Override
    public ExtendedLongHistogramBuilder setAttributesAdvice(List<AttributeKey<?>> attributes) {
      if (delegate instanceof ExtendedLongHistogramBuilder) {
        ((ExtendedLongHistogramBuilder) delegate).setAttributesAdvice(attributes);
      }
      return this;
    }

    @Override
    public LongHistogram build() {
      return new StandardLongHistogram(delegate.build(), view);
    }
  }

  private static final class StandardDoubleHistogram implements ExtendedDoubleHistogram {
    private final DoubleHistogram delegate;
    private final MetricView view;

    private StandardDoubleHistogram(DoubleHistogram delegate, MetricView view) {
      this.delegate = delegate;
      this.view = view;
    }

    @Override
    public boolean isEnabled() {
      return delegate.isEnabled();
    }

    @Override
    public void record(double value) {
      record(value, Attributes.empty());
    }

    @Override
    public void record(double value, Attributes attributes) {
      record(value, attributes, Context.current());
    }

    @Override
    public void record(double value, Attributes attributes, Context context) {
      if (value >= 0 && delegate.isEnabled()) {
        delegate.record(value, view.enrich(attributes, context), context);
        Span.fromContext(context).setAttribute(AiSemanticAttributes.IS_PRE_AGGREGATED, true);
      } else {
        delegate.record(value, attributes, context);
      }
    }

    @Override
    public BoundDoubleHistogram bind(Attributes attributes) {
      return new BoundDoubleHistogram() {
        @Override
        public void record(double value) {
          StandardDoubleHistogram.this.record(value, attributes);
        }

        @Override
        public void record(double value, Context context) {
          StandardDoubleHistogram.this.record(value, attributes, context);
        }
      };
    }
  }

  private static final class StandardLongHistogram implements ExtendedLongHistogram {
    private final LongHistogram delegate;
    private final MetricView view;

    private StandardLongHistogram(LongHistogram delegate, MetricView view) {
      this.delegate = delegate;
      this.view = view;
    }

    @Override
    public boolean isEnabled() {
      return delegate.isEnabled();
    }

    @Override
    public void record(long value) {
      record(value, Attributes.empty());
    }

    @Override
    public void record(long value, Attributes attributes) {
      record(value, attributes, Context.current());
    }

    @Override
    public void record(long value, Attributes attributes, Context context) {
      if (value >= 0 && delegate.isEnabled()) {
        delegate.record(value, view.enrich(attributes, context), context);
        Span.fromContext(context).setAttribute(AiSemanticAttributes.IS_PRE_AGGREGATED, true);
      } else {
        delegate.record(value, attributes, context);
      }
    }

    @Override
    public BoundLongHistogram bind(Attributes attributes) {
      return new BoundLongHistogram() {
        @Override
        public void record(long value) {
          StandardLongHistogram.this.record(value, attributes);
        }

        @Override
        public void record(long value, Context context) {
          StandardLongHistogram.this.record(value, attributes, context);
        }
      };
    }
  }
}
