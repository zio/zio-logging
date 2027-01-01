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
package zio.logging.slf4j.bridge

import org.slf4j.impl.ZioLoggerFactory
import zio.logging.LogFilter
import zio.{ Config, NonEmptyChunk, RuntimeFlag, RuntimeFlags, Scope, Semaphore, Unsafe, ZIO, ZLayer }

object Slf4jBridge {

  val bridgeConfigPath: NonEmptyChunk[String] = bridgeConfigPath(zio.logging.loggerConfigPath)

  def bridgeConfigPath(path: NonEmptyChunk[String]): NonEmptyChunk[String] = path :+ "bridge"

  val logFilterConfigPath: NonEmptyChunk[String] = zio.logging.loggerConfigPath :+ "filter"

  /**
   * initialize SLF4J bridge
   */
  def initialize: ZLayer[Any, Nothing, Unit] = init(LogFilter.acceptAll)

  /**
   * initialize SLF4J bridge with `LogFilter`
   * @param filter Log filter
   */
  def init(filter: LogFilter[Any]): ZLayer[Any, Nothing, Unit] = layer(filter, Slf4jBridgeConfig.default)

  /**
   * initialize SLF4J bridge with `LogFilter`
   * @param filter Log filter
   * @param config SLF4J bridge configuration
   */
  def init(filter: LogFilter[Any], config: Slf4jBridgeConfig): ZLayer[Any, Nothing, Unit] =
    layer(filter, config)

  /**
   * initialize SLF4J bridge with `LogFilter` from configuration. The bridge configuration is read from
   * `bridgeConfigPath`.
   * @param configPath path of the filter configuration
   */
  def init(configPath: NonEmptyChunk[String] = logFilterConfigPath): ZLayer[Any, Config.Error, Unit] =
    layer(configPath, bridgeConfigPath)

  /**
   * initialize SLF4J bridge with `LogFilter` and bridge configuration from configuration
   *
   * @param filterConfigPath the path of the `LogFilter.LogLevelByNameConfig`
   * @param bridgeConfigPath the path of the `Slf4jBridgeConfig`
   */
  def init(
    filterConfigPath: NonEmptyChunk[String],
    bridgeConfigPath: NonEmptyChunk[String]
  ): ZLayer[Any, Config.Error, Unit] =
    layer(filterConfigPath, bridgeConfigPath)

  /**
   * initialize SLF4J bridge without `FiberRef` propagation
   */
  @deprecated("use Slf4jBridge.init with Slf4jBridgeConfig", "2.5.5")
  def initializeWithoutFiberRefPropagation: ZLayer[Any, Nothing, Unit] =
    initWithoutFiberRefPropagation(LogFilter.acceptAll)

  /**
   * initialize SLF4J bridge with `LogFilter`, without `FiberRef` propagation
   * @param filter Log filter
   */
  @deprecated("use Slf4jBridge.init with Slf4jBridgeConfig", "2.5.5")
  def initWithoutFiberRefPropagation(filter: LogFilter[Any]): ZLayer[Any, Nothing, Unit] =
    layer(filter, configWithoutFiberRefPropagation)

  private val initLock = Semaphore.unsafe.make(1)(Unsafe.unsafe)

  private def layer(filter: LogFilter[Any], config: Slf4jBridgeConfig): ZLayer[Any, Nothing, Unit] =
    ZLayer.scoped[Any](make(filter, config))

  private def layer(
    filterConfigPath: NonEmptyChunk[String],
    bridgeConfigPath: NonEmptyChunk[String]
  ): ZLayer[Any, Config.Error, Unit] =
    ZLayer.scoped[Any](make(filterConfigPath, bridgeConfigPath))

  private val configWithoutFiberRefPropagation: Slf4jBridgeConfig =
    Slf4jBridgeConfig(fiberRefPropagation = false, loggerNameLogSpan = true)

  /**
   * Installs the bridge with `filter`, using the runtime of the fiber that runs this effect. It does not turn on
   * fiber-ref propagation.
   *
   * @param filter the filter that decides which records are forwarded
   */
  def make(filter: LogFilter[Any]): ZIO[Any, Nothing, Unit] =
    install(filter, configWithoutFiberRefPropagation)

  /**
   * Installs the bridge with a filter read from config at `configPath`, using the runtime of the fiber that runs this
   * effect. It does not turn on fiber-ref propagation and does not read the bridge configuration.
   *
   * @param configPath the path of the filter configuration
   */
  def make(configPath: NonEmptyChunk[String] = logFilterConfigPath): ZIO[Any, Config.Error, Unit] =
    LogFilter.LogLevelByNameConfig.load(configPath).flatMap(c => make(c.toFilter))

  /**
   * Installs the bridge with a filter and a bridge configuration read from config, using the runtime of the fiber that
   * runs this effect. Fiber-ref propagation, when the bridge configuration turns it on, lasts until the scope closes.
   *
   * @param filterConfigPath the path of the `LogFilter.LogLevelByNameConfig`
   * @param bridgeConfigPath the path of the `Slf4jBridgeConfig`
   */
  def make(
    filterConfigPath: NonEmptyChunk[String],
    bridgeConfigPath: NonEmptyChunk[String]
  ): ZIO[Scope, Config.Error, Unit] =
    for {
      filterConfig <- LogFilter.LogLevelByNameConfig.load(filterConfigPath)
      bridgeConfig <- Slf4jBridgeConfig.load(bridgeConfigPath)
      _            <- make(filterConfig.toFilter, bridgeConfig)
    } yield ()

  def make(filter: LogFilter[Any], config: Slf4jBridgeConfig): ZIO[Scope, Nothing, Unit] =
    ZIO
      .when(config.fiberRefPropagation) {
        ZIO.withRuntimeFlagsScoped(RuntimeFlags.enable(RuntimeFlag.CurrentFiber))
      } *> install(filter, config)

  private def install(filter: LogFilter[Any], config: Slf4jBridgeConfig): ZIO[Any, Nothing, Unit] =
    for {
      runtime <- ZIO.runtime[Any]
      _       <- initLock.withPermit {
                   ZIO.succeed(ZioLoggerFactory.initialize(new ZioLoggerRuntime(runtime, filter, config)))
                 }
    } yield ()
}
