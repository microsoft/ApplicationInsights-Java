// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.applicationinsights.agent.internal.preagg;

import com.azure.monitor.opentelemetry.autoconfigure.implementation.AiSemanticAttributes;
import com.microsoft.applicationinsights.agent.internal.init.AiContextKeys;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.context.Context;
import io.opentelemetry.semconv.HttpAttributes;
import io.opentelemetry.semconv.ServerAttributes;
import io.opentelemetry.semconv.incubating.RpcIncubatingAttributes;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;
import javax.annotation.Nullable;

enum MetricView {
  HTTP_CLIENT_VIEW("http.client.request.duration", httpClientDurationAttributeKeys(), false),
  HTTP_SERVER_VIEW("http.server.request.duration", httpServerDurationAttributeKeys(), true),
  RPC_CLIENT_VIEW("rpc.client.duration", rpcClientDurationAttributeKeys(), false),
  RPC_SERVER_VIEW("rpc.server.duration", rpcServerDurationAttributeKeys(), false);

  private final String instrumentName;

  @SuppressWarnings("ImmutableEnumChecker")
  private final Set<AttributeKey<?>> attributeKeys;

  @SuppressWarnings("ImmutableEnumChecker")
  private final Set<String> attributeNames;

  private final boolean captureSynthetic;

  MetricView(String instrumentName, Set<AttributeKey<?>> attributeKeys, boolean captureSynthetic) {
    this.instrumentName = instrumentName;
    this.captureSynthetic = captureSynthetic;
    Set<AttributeKey<?>> keys = new HashSet<>(attributeKeys);
    keys.add(AiSemanticAttributes.INTERNAL_CONNECTION_STRING);
    keys.add(AiSemanticAttributes.INTERNAL_ROLE_NAME);
    if (captureSynthetic) {
      keys.add(AiSemanticAttributes.IS_SYNTHETIC);
    }
    this.attributeKeys = Collections.unmodifiableSet(keys);
    attributeNames =
        Collections.unmodifiableSet(
            keys.stream().map(AttributeKey::getKey).collect(Collectors.toSet()));
  }

  String getInstrumentName() {
    return instrumentName;
  }

  @Nullable
  static MetricView forName(String instrumentName) {
    for (MetricView view : values()) {
      if (view.instrumentName.equals(instrumentName)) {
        return view;
      }
    }
    return null;
  }

  Set<String> getAttributeNames() {
    return attributeNames;
  }

  Attributes enrich(Attributes incoming, Context context) {
    String connectionString = context.get(AiContextKeys.CONNECTION_STRING);
    String roleName = context.get(AiContextKeys.ROLE_NAME);
    boolean wrongType = incoming.asMap().keySet().stream().anyMatch(this::hasWrongType);
    if (connectionString == null
        && roleName == null
        && !captureSynthetic
        && !wrongType
        && incoming.get(AiSemanticAttributes.INTERNAL_CONNECTION_STRING) == null
        && incoming.get(AiSemanticAttributes.INTERNAL_ROLE_NAME) == null) {
      return incoming;
    }
    AttributesBuilder attributes = incoming.toBuilder();
    if (wrongType) {
      attributes.removeIf(this::hasWrongType);
    }
    if (connectionString == null) {
      attributes.remove(AiSemanticAttributes.INTERNAL_CONNECTION_STRING);
    } else {
      attributes.put(AiSemanticAttributes.INTERNAL_CONNECTION_STRING, connectionString);
    }
    if (roleName == null) {
      attributes.remove(AiSemanticAttributes.INTERNAL_ROLE_NAME);
    } else {
      attributes.put(AiSemanticAttributes.INTERNAL_ROLE_NAME, roleName);
    }
    if (captureSynthetic) {
      attributes.put(AiSemanticAttributes.IS_SYNTHETIC, UserAgents.isBot(incoming));
    }
    return attributes.build();
  }

  private boolean hasWrongType(AttributeKey<?> key) {
    return attributeNames.contains(key.getKey()) && !attributeKeys.contains(key);
  }

  private static Set<AttributeKey<?>> httpClientDurationAttributeKeys() {
    Set<AttributeKey<?>> view = new HashSet<>(3);
    view.add(HttpAttributes.HTTP_RESPONSE_STATUS_CODE);
    view.add(ServerAttributes.SERVER_ADDRESS);
    view.add(ServerAttributes.SERVER_PORT);
    return view;
  }

  private static Set<AttributeKey<?>> httpServerDurationAttributeKeys() {
    Set<AttributeKey<?>> view = new HashSet<>(1);
    view.add(HttpAttributes.HTTP_RESPONSE_STATUS_CODE);
    return view;
  }

  private static Set<AttributeKey<?>> rpcClientDurationAttributeKeys() {
    Set<AttributeKey<?>> view = new HashSet<>(3);
    view.add(RpcIncubatingAttributes.RPC_SYSTEM);
    view.add(ServerAttributes.SERVER_ADDRESS);
    view.add(ServerAttributes.SERVER_PORT);
    return view;
  }

  private static Set<AttributeKey<?>> rpcServerDurationAttributeKeys() {
    Set<AttributeKey<?>> view = new HashSet<>(1);
    view.add(RpcIncubatingAttributes.RPC_SYSTEM);
    return view;
  }
}
