package zio.logging.jul.bridge

import zio.logging.LogFilter
import zio.test.{ Spec, _ }
import zio.{ Cause, Chunk, ConfigProvider, FiberRef, LogLevel, Runtime, ZIO, ZIOAspect }

import java.util.logging.{ Level, Logger }

object JULBridgeSpec extends ZIOSpecDefault {

  final case class LogEntry(
    span: List[String],
    level: LogLevel,
    annotations: Map[String, String],
    message: String,
    cause: Cause[Any]
  )

  override def spec: Spec[Any, Throwable] =
    suite("Slf4jBridge")(
      test("parallel init") {
        for {
          _ <-
            ZIO.foreachPar((1 to 5).toList) { _ =>
              ZIO
                .succeed(Logger.getLogger("SLF4J-LOGGER").warning("Test WARNING!"))
                .provide(JULBridge.initialize)
            }
        } yield assertCompletes
      },
      test("does not run FiberRef.join on log calls") {
        val joins = new java.util.concurrent.atomic.AtomicInteger(0)
        ZIO.scoped[Any] {
          for {
            ref    <- FiberRef.make[Option[String]](
                        initial = None,
                        fork = _ => None,
                        join = (parent, _) => { joins.incrementAndGet(); parent }
                      )
            logger <- ZIO.attempt(Logger.getLogger("test.join"))
            _      <- ref.locally(Some("resource")) {
                        for {
                          _ <- ZIO.attempt(logger.warning("logging inside resource scope 1"))
                          _ <- ZIO.attempt(logger.warning("logging inside resource scope 2"))
                          _ <- ZIO.attempt(logger.warning("logging inside resource scope 3"))
                        } yield ()
                      }
            count  <- ZIO.succeed(joins.get())
          } yield assertTrue(count == 0)
        }
      }.provide(JULBridge.initialize),
      test("parallel fibers propagate distinct annotations and spans") {
        for {
          logger <- ZIO.attempt(Logger.getLogger("test.concurrent"))
          _      <- ZIO.foreachParDiscard(1 to 50) { i =>
                      ZIO.logAnnotate("fiber_id", i.toString) {
                        ZIO.logSpan(s"span_$i") {
                          ZIO.attempt(logger.warning(s"message from fiber $i"))
                        }
                      }
                    }
          output <- ZTestLogger.logOutput
          msgs    = output.filter(_.annotations.get("logger_name").contains("test.concurrent"))
        } yield assertTrue(
          msgs.length == 50,
          msgs.forall { entry =>
            val id = entry.annotations("fiber_id")
            entry.message() == s"message from fiber $id" &&
            entry.spans.exists(_.label == s"span_$id")
          }
        )
      }.provide(JULBridge.initialize),
      test("logs through slf4j") {
        val testFailure = new RuntimeException("test error")
        for {
          _      <-
            (for {
              logger <- ZIO.attempt(Logger.getLogger("test.logger"))
              _      <- ZIO.logSpan("span")(ZIO.attempt(logger.fine("test fine message"))) @@ ZIOAspect
                          .annotated("trace_id", "tId")
              _      <- ZIO.attempt(logger.warning("hello world")) @@ ZIOAspect.annotated("user_id", "uId")
              _      <- ZIO.attempt(logger.warning("3..2..1 ... go!"))
              _      <- ZIO.attempt(logger.log(Level.WARNING, "warn cause", testFailure))
              _      <- ZIO.attempt(logger.log(Level.SEVERE, "severe", testFailure))
              _      <- ZIO.attempt(logger.log(Level.SEVERE, "severe"))
            } yield ()).exit
          output <- ZTestLogger.logOutput
          lines   = output.map { logEntry =>
                      LogEntry(
                        logEntry.spans.map(_.label),
                        logEntry.logLevel,
                        logEntry.annotations,
                        logEntry.message(),
                        logEntry.cause
                      )
                    }
        } yield assertTrue(
          lines == Chunk(
            LogEntry(
              List("test.logger", "span"),
              LogLevel.Debug,
              Map(zio.logging.loggerNameAnnotationKey -> "test.logger", "trace_id" -> "tId"),
              "test fine message",
              Cause.empty
            ),
            LogEntry(
              List("test.logger"),
              LogLevel.Warning,
              Map(zio.logging.loggerNameAnnotationKey -> "test.logger", "user_id" -> "uId"),
              "hello world",
              Cause.empty
            ),
            LogEntry(
              List("test.logger"),
              LogLevel.Warning,
              Map(zio.logging.loggerNameAnnotationKey -> "test.logger"),
              "3..2..1 ... go!",
              Cause.empty
            ),
            LogEntry(
              List("test.logger"),
              LogLevel.Warning,
              Map(zio.logging.loggerNameAnnotationKey -> "test.logger"),
              "warn cause",
              Cause.die(testFailure)
            ),
            LogEntry(
              List("test.logger"),
              LogLevel.Fatal,
              Map(zio.logging.loggerNameAnnotationKey -> "test.logger"),
              "severe",
              Cause.die(testFailure)
            ),
            LogEntry(
              List("test.logger"),
              LogLevel.Fatal,
              Map(zio.logging.loggerNameAnnotationKey -> "test.logger"),
              "severe",
              Cause.empty
            )
          )
        )
      }.provide(JULBridge.initialize),
      test("Implements Logger#getName") {
        for {
          logger <- ZIO.attempt(Logger.getLogger("zio.test.logger"))
        } yield assertTrue(logger.getName == "zio.test.logger")
      }.provide(JULBridge.initialize),
      test("logs through slf4j without fiber ref propagation") {
        for {
          _      <- (for {
                      logger <- ZIO.attempt(Logger.getLogger("test.logger"))
                      _      <- ZIO.logSpan("span")(ZIO.attempt(logger.fine("test fine message"))) @@ ZIOAspect
                                  .annotated("trace_id", "tId")
                      _      <- ZIO.attempt(logger.warning("hello world")) @@ ZIOAspect.annotated("user_id", "uId")
                    } yield ()).exit
          output <- ZTestLogger.logOutput
          lines   = output.map { logEntry =>
                      LogEntry(
                        logEntry.spans.map(_.label),
                        logEntry.logLevel,
                        logEntry.annotations,
                        logEntry.message(),
                        logEntry.cause
                      )
                    }
        } yield assertTrue(
          lines == Chunk(
            LogEntry(
              List("test.logger"),
              LogLevel.Debug,
              Map(zio.logging.loggerNameAnnotationKey -> "test.logger"),
              "test fine message",
              Cause.empty
            ),
            LogEntry(
              List("test.logger"),
              LogLevel.Warning,
              Map(zio.logging.loggerNameAnnotationKey -> "test.logger"),
              "hello world",
              Cause.empty
            )
          )
        )
      }.provide(JULBridge.initializeWithoutFiberRefPropagation),
      test("logs through jul without fiber ref propagation via JULBridgeConfig") {
        for {
          _      <- (for {
                      logger <- ZIO.attempt(Logger.getLogger("test.logger"))
                      _      <- ZIO.logSpan("span")(ZIO.attempt(logger.fine("test fine message"))) @@ ZIOAspect
                                  .annotated("trace_id", "tId")
                      _      <- ZIO.attempt(logger.warning("hello world")) @@ ZIOAspect.annotated("user_id", "uId")
                    } yield ()).exit
          output <- ZTestLogger.logOutput
          lines   = output.map { logEntry =>
                      LogEntry(
                        logEntry.spans.map(_.label),
                        logEntry.logLevel,
                        logEntry.annotations,
                        logEntry.message(),
                        logEntry.cause
                      )
                    }
        } yield assertTrue(
          lines == Chunk(
            LogEntry(
              List("test.logger"),
              LogLevel.Debug,
              Map(zio.logging.loggerNameAnnotationKey -> "test.logger"),
              "test fine message",
              Cause.empty
            ),
            LogEntry(
              List("test.logger"),
              LogLevel.Warning,
              Map(zio.logging.loggerNameAnnotationKey -> "test.logger"),
              "hello world",
              Cause.empty
            )
          )
        )
      }.provide(
        JULBridge.init(LogFilter.acceptAll, JULBridgeConfig(fiberRefPropagation = false, loggerNameLogSpan = true))
      ),
      test("logs through slf4j with filter") {
        filterTest()
      }.provide(
        JULBridge.init(
          LogFilter.logLevelByName(
            LogLevel.Debug,
            "test.logger"      -> LogLevel.Info,
            "test.test.logger" -> LogLevel.Warning
          )
        )
      ),
      test("logs through slf4j with filter from config") {
        filterTest()
      }.provide {
        val configProvider: ConfigProvider = ConfigProvider.fromMap(
          Map(
            "logger/filter/rootLevel"                 -> "DEBUG",
            "logger/filter/mappings/test.logger"      -> "INFO",
            "logger/filter/mappings/test.test.logger" -> "WARN"
          ),
          "/"
        )
        Runtime.setConfigProvider(configProvider) >>> JULBridge.init()
      },
      test("logs through jul with filter from config with disabled loggerNameLogSpan and fiberRefPropagation") {
        filterTest(JULBridgeConfig(loggerNameLogSpan = false, fiberRefPropagation = false))
      }.provide {
        val configProvider: ConfigProvider = ConfigProvider.fromMap(
          Map(
            "logger/filter/rootLevel"                 -> "DEBUG",
            "logger/filter/mappings/test.logger"      -> "INFO",
            "logger/filter/mappings/test.test.logger" -> "WARN",
            "logger/bridge/loggerNameLogSpan"         -> "false",
            "logger/bridge/fiberRefPropagation"       -> "false"
          ),
          "/"
        )
        Runtime.setConfigProvider(configProvider) >>> JULBridge.init()
      },
      test("logs through jul without loggerNameLogSpan") {
        for {
          _      <- (for {
                      logger <- ZIO.attempt(Logger.getLogger("test.logger"))
                      _      <- ZIO.logSpan("span")(ZIO.attempt(logger.warning("hello world"))) @@ ZIOAspect
                                  .annotated("user_id", "uId")
                    } yield ()).exit
          output <- ZTestLogger.logOutput
          lines   = output.map { logEntry =>
                      LogEntry(
                        logEntry.spans.map(_.label),
                        logEntry.logLevel,
                        logEntry.annotations,
                        logEntry.message(),
                        logEntry.cause
                      )
                    }
        } yield assertTrue(
          lines == Chunk(
            LogEntry(
              List("span"),
              LogLevel.Warning,
              Map(zio.logging.loggerNameAnnotationKey -> "test.logger", "user_id" -> "uId"),
              "hello world",
              Cause.empty
            )
          )
        )
      }.provide(
        JULBridge.init(LogFilter.acceptAll, JULBridgeConfig(fiberRefPropagation = true, loggerNameLogSpan = false))
      ),
      test("maps predefined and custom java.util.logging.Level values") {
        class CustomLevel(name: String, value: Int) extends java.util.logging.Level(name, value)
        val cases = List(
          Level.OFF                         -> LogLevel.None,
          Level.SEVERE                      -> LogLevel.Fatal,
          Level.WARNING                     -> LogLevel.Warning,
          Level.INFO                        -> LogLevel.Info,
          Level.CONFIG                      -> LogLevel.Info,
          Level.FINE                        -> LogLevel.Debug,
          Level.FINER                       -> LogLevel.Debug,
          Level.FINEST                      -> LogLevel.Trace,
          Level.ALL                         -> LogLevel.All,
          new CustomLevel("CRITICAL", 1100) -> LogLevel.Fatal,
          new CustomLevel("ALERT", 950)     -> LogLevel.Warning,
          new CustomLevel("NOTICE", 850)    -> LogLevel.Info,
          new CustomLevel("DETAIL", 600)    -> LogLevel.Debug,
          new CustomLevel("VERBOSE", 200)   -> LogLevel.Trace
        )

        for {
          logger  <- ZIO.attempt(Logger.getLogger("test.level.mapping"))
          _       <- ZIO.attempt {
                       cases.foreach { case (julLevel, _) =>
                         logger.log(julLevel, s"${julLevel.getName} msg")
                       }
                     }
          output  <- ZTestLogger.logOutput
          lines    = output.map(entry => (entry.logLevel, entry.message()))
          expected = Chunk.fromIterable(cases.map { case (julLevel, zioLevel) =>
                       (zioLevel, s"${julLevel.getName} msg")
                     })
        } yield assertTrue(lines == expected)
      }.provide(JULBridge.initialize),
      test("filters custom java.util.logging.Level values") {
        class CustomLevel(name: String, value: Int) extends java.util.logging.Level(name, value)
        val notice = new CustomLevel("NOTICE", 850)
        val alert  = new CustomLevel("ALERT", 950)

        for {
          logger <- ZIO.attempt(Logger.getLogger("test.custom.filter"))
          _      <- ZIO.attempt {
                      logger.log(notice, "filtered out")
                      logger.log(alert, "kept")
                    }
          output <- ZTestLogger.logOutput
          lines   = output.map(entry => (entry.logLevel, entry.message()))
        } yield assertTrue(
          lines == Chunk((LogLevel.Warning, "kept"))
        )
      }.provide(
        JULBridge.init(LogFilter.logLevelByName(LogLevel.Warning))
      )
    ) @@ TestAspect.after(removeExistingHandlers) @@ TestAspect.sequential

  def filterTest(config: JULBridgeConfig = JULBridgeConfig.default): ZIO[Any, Nothing, TestResult] =
    for {
      _      <- (for {
                  logger1 <- ZIO.attempt(Logger.getLogger("test.abc"))
                  logger2 <- ZIO.attempt(Logger.getLogger("test.logger.def"))
                  logger3 <- ZIO.attempt(Logger.getLogger("test.test.logger.xyz"))
                  _       <- ZIO.attempt(logger1.fine("test debug message")) @@ ZIOAspect.annotated("user_id", "uId")
                  _       <- ZIO.attempt(logger1.warning("test warning message")) @@ ZIOAspect.annotated("user_id", "uId")
                  _       <- ZIO.attempt(logger2.fine("hello2 world fine"))
                  _       <- ZIO.attempt(logger2.warning("hello2 world warning"))
                  _       <- ZIO.attempt(logger3.info("hello3 world info"))
                  _       <- ZIO.attempt(logger3.warning("hello3 world warning"))
                } yield ()).exit
      output <- ZTestLogger.logOutput
      lines   = output.map { logEntry =>
                  val logSpans = if (config.loggerNameLogSpan) {
                    logEntry.spans.map(_.label)
                  } else {
                    List.empty
                  }

                  LogEntry(
                    logSpans,
                    logEntry.logLevel,
                    logEntry.annotations,
                    logEntry.message(),
                    logEntry.cause
                  )
                }
    } yield assertTrue(
      lines == Chunk(
        LogEntry(
          if (config.loggerNameLogSpan) List("test.abc") else List.empty,
          LogLevel.Debug,
          if (config.fiberRefPropagation) Map(zio.logging.loggerNameAnnotationKey -> "test.abc", "user_id" -> "uId")
          else Map(zio.logging.loggerNameAnnotationKey                            -> "test.abc"),
          "test debug message",
          Cause.empty
        ),
        LogEntry(
          if (config.loggerNameLogSpan) List("test.abc") else List.empty,
          LogLevel.Warning,
          if (config.fiberRefPropagation) Map(zio.logging.loggerNameAnnotationKey -> "test.abc", "user_id" -> "uId")
          else Map(zio.logging.loggerNameAnnotationKey                            -> "test.abc"),
          "test warning message",
          Cause.empty
        ),
        LogEntry(
          if (config.loggerNameLogSpan) List("test.logger.def") else List.empty,
          LogLevel.Warning,
          Map(zio.logging.loggerNameAnnotationKey -> "test.logger.def"),
          "hello2 world warning",
          Cause.empty
        ),
        LogEntry(
          if (config.loggerNameLogSpan) List("test.test.logger.xyz") else List.empty,
          LogLevel.Warning,
          Map(zio.logging.loggerNameAnnotationKey -> "test.test.logger.xyz"),
          "hello3 world warning",
          Cause.empty
        )
      )
    )

  def removeExistingHandlers: ZIO[Any, Nothing, Unit] =
    ZIO.succeed(
      Logger.getLogger("").getHandlers.foreach(Logger.getLogger("").removeHandler(_))
    )

}
