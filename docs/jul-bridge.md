---
id: jul-bridge
title: "java.util.logging bridge"
---

`java.util.logging` (JUL) is the logging package that ships with the JDK; do not confuse it with the Java Platform Logging API, `java.lang.System.Logger`, which has its own [backend](jpl.md). Some third-party libraries log through JUL, most notably the OpenTelemetry Java SDK used by ZIO Telemetry. The `zio-logging-jul-bridge` module adds a JUL `Handler` to the root JUL logger that forwards every JUL record to the ZIO loggers, so those logs get the same format, level filter and destination as your ZIO logs. The module requires Java 17 or later.

To use the bridge, add the module to your build:

```scala
// Routes java.util.logging logs through ZIO Logging
libraryDependencies += "dev.zio" %% "zio-logging-jul-bridge" % "@VERSION@"
```

:::caution[Do not combine with the JPL backend]
With no `System.LoggerFinder` installed, the JDK's `System.Logger` writes to JUL. If the [JPL backend](jpl.md) is installed together with this bridge, ZIO lines go to `System.Logger`, then to JUL, then back through this bridge to the ZIO loggers, which include the JPL backend, so every line goes round in a loop. Use either the JPL backend or the JUL bridge, not both.
:::

## Installing the Bridge

Install the bridge by adding one of the `JULBridge` layers to the `bootstrap` layer of your application:

```scala mdoc:compile-only
import zio.ZIO
import zio.logging.jul.bridge.JULBridge

object BridgeApp extends zio.ZIOAppDefault {
  override val bootstrap: zio.ZLayer[zio.ZIOAppArgs, Any, Any] = JULBridge.init()

  override def run: zio.ZIO[Any, Any, zio.ExitCode] = zio.ZIO.logInfo("Program output").as(zio.ExitCode.success)
}
```

`JULBridge` has the same entry points as the SLF4J bridges: layer constructors (`init` and `initialize`) and scoped effect entry points (`make`, which install the bridge using the runtime of the fiber that runs them). Both can be configured with a `LogFilter` and a `JULBridgeConfig` (either directly or from ZIO `Config`):

| Entry point                      | Type                              | Filter                                           | Bridge config                                                                       |
| -------------------------------- | --------------------------------- | ------------------------------------------------ | ----------------------------------------------------------------------------------- |
| `JULBridge.init(configPath)`     | `ZLayer[Any, Config.Error, Unit]` | from `<configPath>.filter`, default `logger.filter` | from `<configPath>.bridge`, default `logger.bridge`                                 |
| `JULBridge.init(filter)`         | `ZLayer[Any, Nothing, Unit]`      | the given `LogFilter[Any]`                       | `JULBridgeConfig.default` (`fiberRefPropagation = true`, `loggerNameLogSpan = true`) |
| `JULBridge.init(filter, config)` | `ZLayer[Any, Nothing, Unit]`      | the given `LogFilter[Any]`                       | the given `JULBridgeConfig`                                                         |
| `JULBridge.initialize`           | `ZLayer[Any, Nothing, Unit]`      | none, every level is accepted                    | `JULBridgeConfig.default` (`fiberRefPropagation = true`, `loggerNameLogSpan = true`) |
| `JULBridge.make(configPath)`     | `ZIO[Scope, Config.Error, Unit]`  | from `<configPath>.filter`, default `logger.filter` | from `<configPath>.bridge`, default `logger.bridge`                                 |
| `JULBridge.make(filter, config)` | `ZIO[Scope, Nothing, Unit]`       | the given `LogFilter[Any]`                       | the given `JULBridgeConfig`                                                         |

The default root config path is `zio.logging.loggerConfigPath` (`logger`), with sub-paths `JULBridge.logFilterConfigPath()` (`logger.filter`) and `JULBridge.bridgeConfigPath` (`logger.bridge`). When the filter config has no `rootLevel`, the root level is `INFO`. For the full API of every backend and bridge, see [Backends and Bridges](reference-integrations.md).

When the bridge's layer is built, it captures the current ZIO runtime, including the loggers installed at that moment, and every JUL record logged later goes to the loggers in that runtime. Build the logger layer first by putting it on the left of `>>>` or `>+>`, which build their left side first:

```scala mdoc:silent
import zio.{ Runtime, ZLayer }
import zio.logging.consoleJsonLogger
import zio.logging.jul.bridge.JULBridge

val logger = Runtime.removeDefaultLoggers >>> consoleJsonLogger() >+> JULBridge.init()
```

## What Installing the Bridge Changes in JUL

Installing the bridge resets the global JUL configuration. It calls `LogManager#readConfiguration` with the single setting `.level= ALL`, which removes every handler and every level that was configured before, including the settings from `logging.properties` and the default `ConsoleHandler`, and sets the root level to `ALL`. It then adds its own handler to the root logger.

Two consequences follow. First, JUL no longer filters by level: every JUL logger creates a `LogRecord` for every level, and the bridge's `LogFilter` is the only level filter left, so `FINEST` logging in a chatty library costs a record per call even when the filter drops it. Second, any other JUL handler that your code or a library adds after the bridge receives records of every level. Before the bridge is installed, JUL works as configured, so records logged early in startup go to JUL's default handlers rather than to ZIO.

## Filtering Bridged Logs

The bridge runs its `LogFilter` on every record before forwarding it. The filter receives only the level and one annotation, `logger_name`, which holds the JUL logger name; it receives no message, cause, spans or fiber annotations, so a filter on fiber annotations or message text never matches in the bridge. After the bridge accepts a record, the line still passes through the filter of each ZIO logger, such as the console logger's filter, and those filters see the complete record.

The JUL logger name is stored in the log annotation with key `logger_name` (`zio.logging.loggerNameAnnotationKey`). The following extractor reads the logger name from that annotation, or from the ZIO `Trace` when the annotation is missing, and turns it into a log format:

```scala mdoc:silent
import zio.logging.LoggerNameExtractor

val loggerName       = LoggerNameExtractor.loggerNameAnnotationOrTrace
val loggerNameFormat = loggerName.toLogFormat()
```

`LogFilter.LogLevelByNameConfig` uses the same extractor, so a filter built from it applies its levels by JUL logger name. The following filter keeps `INFO` and above by default, `DEBUG` for `zio.logging.jul`, and only `WARN` and above for the `JUL-LOGGER` logger:

```scala mdoc:silent
import zio.LogLevel
import zio.logging.LogFilter

val logFilterConfig = LogFilter.LogLevelByNameConfig(
  LogLevel.Info,
  "zio.logging.jul" -> LogLevel.Debug,
  "JUL-LOGGER"      -> LogLevel.Warning
)

val logFilter: LogFilter[String] = logFilterConfig.toFilter
```

`JULBridge.init()` reads both the log filter from `logger.filter` (`rootLevel` and `mappings` keys) and `JULBridgeConfig` from `logger.bridge`.

`JULBridgeConfig` supports two boolean options, both `true` by default:

- **`fiberRefPropagation`** (default: `true`): When enabled, propagates ZIO's fiber context (annotations and log spans) to bridged JUL log records.
- **`loggerNameLogSpan`** (default: `true`): When enabled, adds a ZIO `LogSpan` named after the JUL logger to each bridged log record.

Mapping keys in `filter.mappings` contain dots, so quote them. The following HOCON keeps `INFO` and above, only `WARN` and above for the OpenTelemetry SDK, and disables the extra logger-name span:

```hocon
logger {
  filter {
    rootLevel = INFO
    mappings {
      "io.opentelemetry" = WARN
    }
  }

  bridge {
    fiberRefPropagation = true
    loggerNameLogSpan = false
  }
}
```

You can also pass `JULBridgeConfig` directly in Scala:

```scala mdoc:compile-only
import zio.logging.LogFilter
import zio.logging.jul.bridge.{ JULBridge, JULBridgeConfig }

val bridgeLayer = JULBridge.init(
  LogFilter.acceptAll,
  JULBridgeConfig(fiberRefPropagation = false, loggerNameLogSpan = false)
)
```

The bridge loads this block with `ZIO.config`, from the `ConfigProvider` of the runtime, so install a provider such as `TypesafeConfigProvider` before the bridge. See [How to Set Log Levels Per Package From Config](how-to-log-levels-from-config.md) for a complete setup.

## Levels and Messages

Each JUL record becomes one ZIO log record. The record's logger name becomes the `logger_name` annotation and (when `loggerNameLogSpan` is `true`, the default) an extra log span named after the logger, and its `Throwable`, when there is one, becomes the cause as `Cause.die(throwable)`. JUL levels map to ZIO levels as follows:

| JUL `Level`     | ZIO `LogLevel` |
| --------------- | -------------- |
| `SEVERE`        | `Fatal`        |
| `WARNING`       | `Warning`      |
| `INFO`          | `Info`         |
| `CONFIG`        | `Info`         |
| `FINE`, `FINER` | `Debug`        |
| `FINEST`        | `Trace`        |
| `ALL`           | `All`          |
| `OFF`           | `None`         |

`SEVERE` maps to `Fatal`, not `Error`, so a library's `SEVERE` records appear as `FATAL` in your output and pass any filter set to `ERROR`. Levels outside this table, such as custom `Level` subclasses, are not supported: publishing such a record throws a `NoSuchElementException` in the calling code.

:::caution[Message parameters are not filled in]
The bridge uses the record's raw message. JUL parameters are not substituted, so `logger.log(Level.INFO, "User {0} logged in", userId)` is logged as `User {0} logged in`, and resource-bundle keys are not localized. Build the final message string before passing it to JUL where you control the call.
:::

## Fiber-Ref Propagation

A Java library that runs inside a ZIO effect logs on the thread of the calling fiber. Fiber-ref propagation lets the bridge read that fiber's state, so the library's lines carry the fiber's log annotations and log spans. By default (`JULBridgeConfig.default`), `fiberRefPropagation` is `true`, so `JULBridge.init`, `JULBridge.initialize`, and `JULBridge.make` enable `RuntimeFlag.CurrentFiber` in their scope, which makes ZIO record in a thread-local which fiber is running on each thread; ZIO documents this runtime flag as having a performance cost. When you do not need fiber annotations on library lines, set `fiberRefPropagation = false` in `JULBridgeConfig` (via `logger.bridge.fiberRefPropagation = false` in config, or `JULBridge.init(filter, JULBridgeConfig(fiberRefPropagation = false, loggerNameLogSpan = true))`), and the lines carry only the logger name, its span (if `loggerNameLogSpan` is `true`), and what was set in the runtime that the bridge captured. (The older `JULBridge.initializeWithoutFiberRefPropagation` and `JULBridge.initWithoutFiberRefPropagation` layers are deprecated in favor of `JULBridge.init` with `JULBridgeConfig`.) Lines logged from threads that run no fiber never carry fiber annotations. The [SLF4J v2 bridge page](slf4j2-bridge.md#fiber-ref-propagation) describes the trade-off in more detail.

## Examples

You can find the source code [here](https://github.com/zio/zio-logging/tree/master/examples)

### JUL Bridge with JSON Console Logger

The following application logs through a JUL logger and a ZIO logger. The JUL logger name and the ZIO logger name appear in the JSON output, filtered by level:

```scala mdoc:compile-only
import zio.logging.jul.bridge.JULBridge
import zio.logging.{ ConsoleLoggerConfig, LogAnnotation, LogFilter, LogFormat, LoggerNameExtractor, consoleJsonLogger }
import zio.{ ExitCode, LogLevel, Runtime, Scope, ZIO, ZIOAppArgs, ZIOAppDefault, ZLayer }

import java.util.UUID

object JULBridgeExampleApp extends ZIOAppDefault {

  private val julLogger = java.util.logging.Logger.getLogger("JUL-LOGGER")

  private val logFilterConfig = LogFilter.LogLevelByNameConfig(
    LogLevel.Info,
    "JUL-LOGGER" -> LogLevel.Warning
  )

  private val logFormat = LogFormat.label(
    "name",
    LoggerNameExtractor.loggerNameAnnotationOrTrace.toLogFormat()
  ) + LogFormat.logAnnotation(LogAnnotation.UserId) + LogFormat.logAnnotation(
    LogAnnotation.TraceId
  ) + LogFormat.default

  private val loggerConfig = ConsoleLoggerConfig(logFormat, logFilterConfig)

  override val bootstrap: ZLayer[ZIOAppArgs, Any, Any] =
    Runtime.removeDefaultLoggers >>> consoleJsonLogger(loggerConfig) >+> JULBridge.init(loggerConfig.toFilter)

  private val uuids = List.fill(2)(UUID.randomUUID())

  override def run: ZIO[Scope, Any, ExitCode] =
    for {
      _ <- ZIO.logInfo("Start")
      _ <- ZIO.foreachPar(uuids) { u =>
        ZIO.succeed(julLogger.info("Test INFO!")) *> ZIO.succeed(
          julLogger.warning("Test WARNING!")
        ) @@ LogAnnotation.UserId(
          u.toString
        )
      } @@ LogAnnotation.TraceId(UUID.randomUUID())
      _ <- ZIO.logDebug("Done")
    } yield ExitCode.success

}
```

The `JUL-LOGGER` mapping drops the JUL `INFO` records, and the root level `INFO` drops the final `DEBUG` line. Expected console output:

```
{"name":"zio.logging.example.JULBridgeExampleApp","timestamp":"2024-05-26T13:50:20.683283+02:00","level":"INFO","thread":"zio-fiber-1143120685","message":"Start"}
{"name":"JUL-LOGGER","user_id":"85f762cc-e62c-4576-9f14-6a3ad0918d99","trace_id":"08e9e10a-d3c5-4f90-8627-2ae4ddee1522","timestamp":"2024-05-26T13:50:20.714288+02:00","level":"WARN","thread":"zio-fiber-1911711828","message":"Test WARNING!"}
{"name":"JUL-LOGGER","user_id":"47850c02-bb60-4b6a-9c0f-0aa095066d10","trace_id":"08e9e10a-d3c5-4f90-8627-2ae4ddee1522","timestamp":"2024-05-26T13:50:20.714288+02:00","level":"WARN","thread":"zio-fiber-1801412106","message":"Test WARNING!"}
```

## Feature Changes

### Version 2.6.0

Bridge configuration (`JULBridgeConfig`) was added alongside filter configuration:

- `JULBridge.init(configPath)` and `JULBridge.make(configPath)` now take the **root** configuration path (defaulting to `zio.logging.loggerConfigPath`, i.e. `logger`), reading the log filter from `<configPath>.filter` and `JULBridgeConfig` from `<configPath>.bridge`. In previous versions, `configPath` was the filter path itself (defaulting to `logger.filter`).
- `JULBridge.logFilterConfigPath` changed from a `val` to `def logFilterConfigPath(path: NonEmptyChunk[String] = zio.logging.loggerConfigPath): NonEmptyChunk[String]`.
- `JULBridge.make(filter)` was replaced by `JULBridge.make(filter, config): ZIO[Scope, Nothing, Unit]`, and `JULBridge.make(configPath)` now requires `Scope` (`ZIO[Scope, Config.Error, Unit]`).
- `ZioLoggerRuntime` now takes `JULBridgeConfig` as a third constructor parameter.
- `JULBridge.initializeWithoutFiberRefPropagation` and `JULBridge.initWithoutFiberRefPropagation` are deprecated in favor of `JULBridge.init` with `JULBridgeConfig`.
