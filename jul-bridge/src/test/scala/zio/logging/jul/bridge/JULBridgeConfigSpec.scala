/*
 * Copyright 2019-2026 John A. De Goes and the ZIO Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package zio.logging.jul.bridge

import zio.test._
import zio.{ Config, ConfigProvider }

object JULBridgeConfigSpec extends ZIOSpecDefault {
  private val configPath = JULBridge.bridgeConfigPath

  private def testConfig(
    name: String,
    configMap: Map[String, String],
    expected: JULBridgeConfig
  ) =
    test(name) {
      val configProvider = ConfigProvider.fromMap(configMap, "/")

      JULBridgeConfig
        .load(configPath)
        .provide(zio.Runtime.setConfigProvider(configProvider))
        .map(actual => assertTrue(actual == expected))
    }

  private def testErrorConfig(
    name: String,
    configMap: Map[String, String],
    assertion: Assertion[Config.Error]
  ) =
    test(name) {
      val configProvider = ConfigProvider.fromMap(configMap, "/")

      JULBridgeConfig
        .load(configPath)
        .provide(zio.Runtime.setConfigProvider(configProvider))
        .exit
        .map(exit => assert(exit)(Assertion.fails(assertion)))
    }

  val spec: Spec[Environment, Any] = suite("JULBridgeConfig") {
    suite("config loading")(
      testConfig(
        "load valid config with all values",
        Map(
          "logger/bridge/fiberRefPropagation" -> "false",
          "logger/bridge/loggerNameLogSpan"   -> "false"
        ),
        JULBridgeConfig(fiberRefPropagation = false, loggerNameLogSpan = false)
      ),
      testConfig(
        "load default config with missing values",
        Map.empty,
        JULBridgeConfig.default
      ),
      testConfig(
        "load partial config with some values",
        Map("logger/bridge/loggerNameLogSpan" -> "false"),
        JULBridgeConfig.default.copy(loggerNameLogSpan = false)
      ),
      test("equals config with same sources") {
        val configProvider = ConfigProvider.fromMap(
          Map(
            "logger/bridge/fiberRefPropagation" -> "false",
            "logger/bridge/loggerNameLogSpan"   -> "true"
          ),
          "/"
        )

        (for {
          c1 <- JULBridgeConfig.load(configPath)
          c2 <- JULBridgeConfig.load(configPath)
        } yield assertTrue(c1 == c2)).provide(zio.Runtime.setConfigProvider(configProvider))
      },
      testErrorConfig(
        "fail on invalid boolean value",
        Map("logger/bridge/fiberRefPropagation" -> "not-a-boolean"),
        Assertion.anything
      )
    )
  }
}
