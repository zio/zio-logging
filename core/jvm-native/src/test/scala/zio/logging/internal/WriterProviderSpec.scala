package zio.logging.internal

import zio.logging.{ FileLoggerConfig, LogFilter, LogFormat, fileLogger }
import zio.test._
import zio.{ Runtime, ZIO }

import java.nio.charset.StandardCharsets
import java.nio.file.{ FileSystems, Files, Paths }
import java.time.temporal.ChronoUnit
import java.time.{ LocalDate, LocalDateTime }
import java.util.concurrent.atomic.AtomicReference

object WriterProviderSpec extends ZIOSpecDefault {

  val spec: Spec[Environment, Any] = suite("WriterProvider")(
    test("Make path include date") {
      import WriterProvider.TimeBasedRollingWriterProvider.makePath

      val localDateTime = LocalDate.of(2023, 3, 21).atStartOfDay()
      val cases         = List(
        Paths.get("/tmp", "file_app")         -> Paths.get("/tmp", "file_app-2023-03-21"),
        Paths.get("/tmp", "file_app.log")     -> Paths.get("/tmp", "file_app-2023-03-21.log"),
        Paths.get("/tmp", "file.app.log")     -> Paths.get("/tmp", "file.app-2023-03-21.log"),
        Paths.get("/tmp", "file.app.out.log") -> Paths.get("/tmp", "file.app.out-2023-03-21.log"),
        Paths.get("/tmp", "a", "b", "c")      -> Paths.get("/tmp", "a", "b", "c-2023-03-21"),
        Paths.get("/tmp", "a", "b", "c.log")  -> Paths.get("/tmp", "a", "b", "c-2023-03-21.log"),
        Paths.get("file_app")                 -> Paths.get("file_app-2023-03-21"),
        Paths.get("file_app.log")             -> Paths.get("file_app-2023-03-21.log"),
        Paths.get("file.app.log")             -> Paths.get("file.app-2023-03-21.log"),
        Paths.get("file.app.out.log")         -> Paths.get("file.app.out-2023-03-21.log"),
        Paths.get(".", "file_app.log")        -> Paths.get(".", "file_app-2023-03-21.log"),
        Paths.get("a", "b", "c")              -> Paths.get("a", "b", "c-2023-03-21"),
        Paths.get("a", "b", "c.log")          -> Paths.get("a", "b", "c-2023-03-21.log"),
        Paths.get(".", "a", "b", "c")         -> Paths.get(".", "a", "b", "c-2023-03-21"),
        Paths.get(".", "a", "b", "c.log")     -> Paths.get(".", "a", "b", "c-2023-03-21.log")
      )

      cases.map { case (source, expected) =>
        assertTrue(makePath(source, localDateTime) == expected)
      }.reduce(_ && _)
    },
    test("Called multiple times with same time, if it return same writer") {
      val timeRef = new AtomicReference[LocalDateTime](LocalDateTime.now())

      val testMakeNewTime: () => LocalDateTime = () => timeRef.get()

      val writerProvider = WriterProvider.TimeBasedRollingWriterProvider(
        destination = FileSystems.getDefault.getPath("/tmp/file_app"),
        charset = StandardCharsets.UTF_8,
        bufferedIOSize = Some(1),
        time = testMakeNewTime
      )

      val parallelExecution = ZIO
        .foreachPar(1 to 5)(_ => ZIO.succeed(writerProvider.writer))

      for {
        sameWriter1 <- parallelExecution.map(_.toSet)
        _            = timeRef.set(LocalDateTime.now().plusDays(1))
        sameWriter2 <- parallelExecution.map(_.toSet)
      } yield assertTrue(sameWriter1.size == 1 && sameWriter2.size == 1 && sameWriter1 != sameWriter2)
    } @@ TestAspect.unix,
    test("fileLogger with TimeBasedRollingPolicy and relative path without parent") {
      val config = FileLoggerConfig(
        Paths.get("rel.log"),
        LogFormat.default,
        LogFilter.LogLevelByNameConfig.default,
        rollingPolicy = Some(FileLoggerConfig.FileRollingPolicy.TimeBasedRollingPolicy)
      )

      val expectedPath = WriterProvider.TimeBasedRollingWriterProvider.makePath(
        config.destination,
        LocalDateTime.now().truncatedTo(ChronoUnit.DAYS)
      )

      ZIO.acquireReleaseWith(ZIO.unit)(_ => ZIO.succeed(Files.deleteIfExists(expectedPath)).ignore) { _ =>
        for {
          _       <- ZIO.logInfo("hello").provide(Runtime.removeDefaultLoggers >>> fileLogger(config))
          content <- ZIO.attempt(new String(Files.readAllBytes(expectedPath), StandardCharsets.UTF_8))
        } yield assertTrue(content.contains("hello"))
      }
    }
  )
}
