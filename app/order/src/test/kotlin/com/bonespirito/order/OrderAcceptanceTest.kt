package com.bonespirito.order

import org.junit.platform.suite.api.ConfigurationParameter
import org.junit.platform.suite.api.IncludeEngines
import org.junit.platform.suite.api.SelectClasspathResource
import org.junit.platform.suite.api.Suite

/**
 * Roda os .feature deste contexto. Cenário marcado `@pending` fica de fora,
 * pelo filtro em junit-platform.properties. A tag sai de um cenário por vez.
 */
@Suite
@IncludeEngines("cucumber")
@SelectClasspathResource("features")
@ConfigurationParameter(key = "cucumber.glue", value = "com.bonespirito.order.acceptance")
class OrderAcceptanceTest
