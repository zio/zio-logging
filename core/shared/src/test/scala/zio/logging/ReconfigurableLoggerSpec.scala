package zio.logging

import zio.test._
import zio.{ Chunk, Config, ConfigProvider, LogLevel, Queue, Runtime, Schedule, ZIO, ZLayer, _ }

object ReconfigurableLoggerSpec extends ZIOSpecDefault {

  private def makeQueueLogger(queue: Queue[String])(config: ConsoleLoggerConfig): ZLogger[String, Any] =
    config.format.toLogger.map { line =>
      zio.Unsafe.unsafe { implicit u =>
        Runtime.default.unsafe.run(queue.offer(line))
      }
    }.filter(config.toFilter)

  def configuredLogger(
    queue: zio.Queue[String]
  ): ZLayer[Any, Config.Error, Unit] =
    ZLayer.scoped {
      for {
        logger <- ReconfigurableLogger
                    .make[Any, Config.Error, String, Any, ConsoleLoggerConfig](
                      ConsoleLoggerConfig.load(),
                      (config, _) => ZIO.succeed(makeQueueLogger(queue)(config)),
                      Schedule.fixed(200.millis)
                    )
        _      <- ZIO.withLoggerScoped(logger)
      } yield ()
    }

  val spec: Spec[Environment, Any] = suite("ReconfigurableLogger2")(
    test("log with changed config") {

      val initialProperties = Map(
        "logger/format"                                              -> "%message",
        "logger/filter/rootLevel"                                    -> LogLevel.Info.label,
        "logger/filter/mappings/zio.logging.example.LivePingService" -> LogLevel.Debug.label
      )

      for {
        _ <- ZIO.foreach(initialProperties) { case (k, v) =>
               TestSystem.putProperty(k, v).as(k -> v)
             }

        queue <- Queue.unbounded[String]

        runTest =
          for {
            _         <- ZIO.logInfo("info")
            _         <- ZIO.logDebug("debug")
            elements1 <- queue.takeAll
            _         <- TestSystem.putProperty("logger/format", "%level %message")
            _         <- ZIO.sleep(1000.millis)
            _         <- ZIO.logWarning("warn")
            _         <- ZIO.logDebug("debug")
            elements2 <- queue.takeAll
            _         <- TestSystem.putProperty("logger/format", "L: %level M: %message")
            _         <- TestSystem.putProperty("logger/filter/rootLevel", LogLevel.Debug.label)
            _         <- ZIO.sleep(1000.millis)
            _         <- ZIO.logDebug("debug")
            elements3 <- queue.takeAll
          } yield assertTrue(
            elements1 == Chunk("info") && elements2 == Chunk("WARN warn") && elements3 == Chunk(
              "L: DEBUG M: debug"
            )
          )

        result <-
          runTest.provide(
            Runtime.removeDefaultLoggers >>> Runtime
              .setConfigProvider(ConfigProvider.fromProps("/")) >>> configuredLogger(queue)
          )
      } yield result

    } @@ TestAspect.withLiveClock,
    test("continue reloading after loadConfig fails") {
      val config1 = ConsoleLoggerConfig(LogFormat.line, LogFilter.LogLevelByNameConfig.default)
      val config2 =
        ConsoleLoggerConfig(LogFormat.text("UPDATED: ") + LogFormat.line, LogFilter.LogLevelByNameConfig.default)

      for {
        queue                                            <- Queue.unbounded[String]
        calls                                            <- Ref.make(0)
        load: ZIO[Any, Config.Error, ConsoleLoggerConfig] =
          calls.updateAndGet(_ + 1).flatMap {
            case 1 => ZIO.succeed(config1)
            case 2 => ZIO.fail(Config.Error.SourceUnavailable(Chunk.empty, "file is being replaced", Cause.empty))
            case 3 => ZIO.dieMessage("unexpected defect")
            case _ => ZIO.succeed(config2)
          }
        _                                                <- ZIO
                                                              .scoped[Any] {
                                                                for {
                                                                  logger <- ReconfigurableLogger.make[Any, Config.Error, String, Any, ConsoleLoggerConfig](
                                                                              load,
                                                                              (config, _) => ZIO.succeed(makeQueueLogger(queue)(config)),
                                                                              Schedule.fixed(100.millis)
                                                                            )
                                                                  _      <- ZIO.withLoggerScoped(logger)
                                                                  _      <- ZIO.logInfo("first")
                                                                  _      <- TestClock.adjust(100.millis)
                                                                  _      <- ZIO.logInfo("after failure")
                                                                  _      <- TestClock.adjust(100.millis)
                                                                  _      <- ZIO.logInfo("after defect")
                                                                  _      <- TestClock.adjust(100.millis)
                                                                  _      <- ZIO.logInfo("after recovery")
                                                                } yield ()
                                                              }
        logs                                             <- queue.takeAll
        testLogs                                         <- ZTestLogger.logOutput
        reloadErrors                                      = testLogs.filter(e =>
                                                              e.logLevel == LogLevel.Error &&
                                                                e.message() == "Failed to reload logger configuration"
                                                            )
        n                                                <- calls.get
      } yield assertTrue(
        n == 4,
        logs == Chunk("first", "after failure", "after defect", "UPDATED: after recovery"),
        reloadErrors.size == 2
      )
    },
    test("continue reloading after makeLogger fails") {
      val config1 = ConsoleLoggerConfig(LogFormat.line, LogFilter.LogLevelByNameConfig.default)
      val config2 =
        ConsoleLoggerConfig(LogFormat.text("UPDATED: ") + LogFormat.line, LogFilter.LogLevelByNameConfig.default)

      for {
        queue      <- Queue.unbounded[String]
        loadCalls  <- Ref.make(0)
        makeCalls  <- Ref.make(0)
        load        = loadCalls.updateAndGet(_ + 1).map {
                        case 1 => config1
                        case _ => config2
                      }
        makeLogger  = (config: ConsoleLoggerConfig, _: Option[ZLogger[String, Any]]) =>
                        makeCalls.updateAndGet(_ + 1).flatMap {
                          case 2 => ZIO.fail("transient makeLogger error")
                          case _ => ZIO.succeed(makeQueueLogger(queue)(config))
                        }
        _          <- ZIO
                        .scoped[Any] {
                          for {
                            logger <- ReconfigurableLogger.make[Any, String, String, Any, ConsoleLoggerConfig](
                                        load,
                                        makeLogger,
                                        Schedule.fixed(100.millis)
                                      )
                            _      <- ZIO.withLoggerScoped(logger)
                            _      <- ZIO.logInfo("first")
                            _      <- TestClock.adjust(100.millis)
                            _      <- ZIO.logInfo("after makeLogger failure")
                            _      <- TestClock.adjust(100.millis)
                            _      <- ZIO.logInfo("after recovery")
                          } yield ()
                        }
                        .unit
                        .provideLayer(Runtime.removeDefaultLoggers)
        logs       <- queue.takeAll
        totalLoads <- loadCalls.get
        totalMakes <- makeCalls.get
      } yield assertTrue(
        totalLoads == 3,
        totalMakes == 3,
        logs == Chunk("first", "after makeLogger failure", "UPDATED: after recovery")
      )
    }
  )
}
