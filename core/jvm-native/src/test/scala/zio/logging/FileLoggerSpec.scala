package zio.logging

import zio._
import zio.test._

import java.nio.file.Files
import scala.jdk.CollectionConverters._

object FileLoggerSpec extends ZIOSpecDefault {

  val spec: Spec[Environment, Any] = suite("FileLogger")(
    test("fileLogger does not mix lines when multiple fibers log concurrently") {
      val fiberCount    = 16
      val repeatCount   = 2999
      val expectedCount = fiberCount * (repeatCount + 1)
      val text          = "x" * 50

      ZIO.acquireReleaseWith(ZIO.attempt(Files.createTempFile("zio-logging-concurrent", ".log")))(path =>
        ZIO.attempt(Files.deleteIfExists(path)).ignore
      ) { file =>
        val config = FileLoggerConfig(file, LogFormat.line, LogFilter.LogLevelByNameConfig.default)
        for {
          _     <- ZIO
                     .foreachParDiscard(1 to fiberCount)(_ => ZIO.logInfo(text).repeatN(repeatCount))
                     .provide(Runtime.removeDefaultLoggers >>> fileLogger(config))
          lines <- ZIO.attempt(Files.readAllLines(file).asScala.toVector)
        } yield assertTrue(
          lines.size == expectedCount,
          lines.forall(_ == text)
        )
      }
    }
  )
}
