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

import zio.{ Config, NonEmptyChunk, ZIO, ZLayer }

/**
 * JUL bridge configuration
 */
case class JULBridgeConfig(fiberRefPropagation: Boolean, loggerNameLogSpan: Boolean)

object JULBridgeConfig {
  val default: JULBridgeConfig = JULBridgeConfig(fiberRefPropagation = true, loggerNameLogSpan = true)

  val config: Config[JULBridgeConfig] = {

    val fiberRefPropagationConfig = Config.boolean("fiberRefPropagation").withDefault(true)
    val loggerNameLogSpanConfig   = Config.boolean("loggerNameLogSpan").withDefault(true)

    (fiberRefPropagationConfig ++ loggerNameLogSpanConfig).map { case (fiberRefPropagation, loggerNameLogSpan) =>
      JULBridgeConfig(fiberRefPropagation, loggerNameLogSpan)
    }
  }

  def load(
    configPath: NonEmptyChunk[String] = JULBridge.bridgeConfigPath
  ): ZIO[Any, Config.Error, JULBridgeConfig] =
    ZIO.config(JULBridgeConfig.config.nested(configPath.head, configPath.tail: _*))

  def make(
    configPath: NonEmptyChunk[String] = JULBridge.bridgeConfigPath
  ): ZLayer[Any, Config.Error, JULBridgeConfig] =
    ZLayer.fromZIO(load(configPath))
}
