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

import zio.logging.LogFilter
import zio.{ Cause, Fiber, FiberId, FiberRef, FiberRefs, LogLevel, Runtime, Trace, Unsafe }

import java.util.logging.{ Handler, Level, LogRecord }

final class ZioLoggerRuntime(runtime: Runtime[Any], filter: LogFilter[Any], config: JULBridgeConfig) extends Handler {

  override def publish(record: LogRecord): Unit = {
    val logLevel = ZioLoggerRuntime.toLogLevel(record.getLevel)
    if (!isEnabled(record.getLoggerName, logLevel)) {
      return
    }

    Unsafe.unsafe { implicit u =>
      val msg       = record.getMessage
      val name      = record.getLoggerName
      val throwable = record.getThrown

      val trace        = Trace.empty
      val fiberId      = FiberId.Gen.Live.make(trace)
      val currentFiber = Fiber._currentFiber.get()

      val currentFiberRefs = if (currentFiber eq null) {
        runtime.fiberRefs
      } else {
        currentFiber.unsafe.getFiberRefs()
      }

      val logSpans   = if (config.loggerNameLogSpan) {
        List(zio.LogSpan(name, java.lang.System.currentTimeMillis()))
      } else {
        List.empty
      }
      val loggerName = (zio.logging.loggerNameAnnotationKey -> name)

      val fiberRefs = runtime.fiberRefs
        .updatedAs(fiberId)(FiberRef.currentLogSpan, logSpans ++ currentFiberRefs.getOrDefault(FiberRef.currentLogSpan))
        .updatedAs(fiberId)(
          FiberRef.currentLogAnnotations,
          currentFiberRefs.getOrDefault(FiberRef.currentLogAnnotations) + loggerName
        )

      val fiberRuntime = zio.internal.FiberRuntime(fiberId, fiberRefs, runtime.runtimeFlags)

      val cause = if (throwable != null) {
        Cause.die(throwable)
      } else {
        Cause.empty
      }

      fiberRuntime.log(() => msg, cause, Some(logLevel), trace)

    }
  }

  override def flush(): Unit = ()

  override def close(): Unit = ()

  private def isEnabled(name: String, logLevel: LogLevel): Boolean =
    filter(
      Trace(name, "", 0),
      FiberId.None,
      logLevel,
      () => "",
      Cause.empty,
      FiberRefs.empty,
      List.empty,
      Map(zio.logging.loggerNameAnnotationKey -> name)
    )
}

object ZioLoggerRuntime {

  private def toLogLevel(level: Level): LogLevel = {
    val value = level.intValue()
    if (value == Level.OFF.intValue()) LogLevel.None
    else if (value >= Level.SEVERE.intValue()) LogLevel.Fatal
    else if (value >= Level.WARNING.intValue()) LogLevel.Warning
    else if (value >= Level.CONFIG.intValue()) LogLevel.Info
    else if (value >= Level.FINER.intValue()) LogLevel.Debug
    else if (value > Level.ALL.intValue()) LogLevel.Trace
    else LogLevel.All
  }
}
